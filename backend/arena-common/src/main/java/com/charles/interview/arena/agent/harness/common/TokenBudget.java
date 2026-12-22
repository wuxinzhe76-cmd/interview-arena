package com.charles.interview.arena.agent.harness.common;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import lombok.extern.slf4j.Slf4j;

/**
 * 分布式 Token 预算管理器（Token Budget，Harness L5 资源/熵管理）
 * <p>
 * 三级预算控制：全局日预算 / 单会话预算 / 单轮预算。
 * <ul>
 *   <li>生产模式（注入 {@link StringRedisTemplate}）：通过 Redis Lua 脚本原子检查与扣减，
 *       保证多实例部署下不超卖、跨天按日期 Key 自动隔离。</li>
 *   <li>降级 / 单测模式（无 Redis 或 Redis 异常）：自动回退本地原子计数器，保证业务不中断。</li>
 * </ul>
 */
@Slf4j
public class TokenBudget {

    public enum BudgetStatus {
        OK,
        SESSION_STOP,
        GLOBAL_STOP
    }

    private static final String DAILY_KEY_PREFIX = "arena:budget:daily:";
    private static final String SESSION_KEY_PREFIX = "arena:budget:session:";
    private static final String ROUND_KEY_PREFIX = "arena:budget:round:";

    private static final int DAILY_TTL_SECONDS = 48 * 3600;
    private static final int SESSION_TTL_SECONDS = 4 * 3600;

    /**
     * Lua 原子累加三级预算（KEYS: daily, session, round; ARGV: tokens, dailyTtl, sessionTtl）
     */
    private static final DefaultRedisScript<Long> CONSUME_SCRIPT = new DefaultRedisScript<>(
            """
            local tokens = tonumber(ARGV[1])
            local dailyTtl = tonumber(ARGV[2])
            local sessionTtl = tonumber(ARGV[3])
            local g = redis.call('INCRBY', KEYS[1], tokens)
            if redis.call('TTL', KEYS[1]) < 0 then redis.call('EXPIRE', KEYS[1], dailyTtl) end
            local s = redis.call('INCRBY', KEYS[2], tokens)
            if redis.call('TTL', KEYS[2]) < 0 then redis.call('EXPIRE', KEYS[2], sessionTtl) end
            local r = redis.call('INCRBY', KEYS[3], tokens)
            if redis.call('TTL', KEYS[3]) < 0 then redis.call('EXPIRE', KEYS[3], sessionTtl) end
            return g
            """,
            Long.class);

    /**
     * Lua 原子检查并预扣（防止多实例并发超卖）
     * 返回：1=成功，-1=全局日预算不足，-2=会话预算不足，-3=单轮预算不足
     */
    private static final DefaultRedisScript<Long> TRY_CONSUME_SCRIPT = new DefaultRedisScript<>(
            """
            local tokens = tonumber(ARGV[1])
            local gLimit = tonumber(ARGV[2])
            local sLimit = tonumber(ARGV[3])
            local rLimit = tonumber(ARGV[4])
            local dailyTtl = tonumber(ARGV[5])
            local sessionTtl = tonumber(ARGV[6])
            local g = tonumber(redis.call('GET', KEYS[1]) or '0')
            local s = tonumber(redis.call('GET', KEYS[2]) or '0')
            local r = tonumber(redis.call('GET', KEYS[3]) or '0')
            if g + tokens > gLimit then return -1 end
            if s + tokens > sLimit then return -2 end
            if r + tokens > rLimit then return -3 end
            redis.call('INCRBY', KEYS[1], tokens)
            if redis.call('TTL', KEYS[1]) < 0 then redis.call('EXPIRE', KEYS[1], dailyTtl) end
            redis.call('INCRBY', KEYS[2], tokens)
            if redis.call('TTL', KEYS[2]) < 0 then redis.call('EXPIRE', KEYS[2], sessionTtl) end
            redis.call('INCRBY', KEYS[3], tokens)
            if redis.call('TTL', KEYS[3]) < 0 then redis.call('EXPIRE', KEYS[3], sessionTtl) end
            return 1
            """,
            Long.class);

    private static final DefaultRedisScript<Long> RECORD_GLOBAL_SCRIPT = new DefaultRedisScript<>(
            """
            local tokens = tonumber(ARGV[1])
            local dailyTtl = tonumber(ARGV[2])
            local g = redis.call('INCRBY', KEYS[1], tokens)
            if redis.call('TTL', KEYS[1]) < 0 then redis.call('EXPIRE', KEYS[1], dailyTtl) end
            return g
            """,
            Long.class);

    private final int globalBudget;
    private final int perSessionBudget;
    private final int perRoundBudget;
    private final StringRedisTemplate redisTemplate;

    private final AtomicInteger globalConsumed = new AtomicInteger(0);
    private volatile LocalDate globalDay = LocalDate.now();
    private final Map<String, AtomicInteger> sessionConsumed = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> roundConsumed = new ConcurrentHashMap<>();

    public TokenBudget(int globalBudget, int perSessionBudget, int perRoundBudget, StringRedisTemplate redisTemplate) {
        this.globalBudget = globalBudget;
        this.perSessionBudget = perSessionBudget;
        this.perRoundBudget = perRoundBudget;
        this.redisTemplate = redisTemplate;
        log.info("Token 预算初始化: mode={}, globalDaily={}, perSession={}, perRound={}",
                redisTemplate != null ? "REDIS_LUA" : "LOCAL_MEMORY",
                globalBudget, perSessionBudget, perRoundBudget);
    }

    public TokenBudget(int globalBudget, int perSessionBudget, int perRoundBudget) {
        this(globalBudget, perSessionBudget, perRoundBudget, null);
    }

    public TokenBudget() {
        this(100000, 20000, 5000, null);
    }

    private String dailyKey() {
        return DAILY_KEY_PREFIX + LocalDate.now();
    }

    private String sessionKey(String sessionId) {
        return SESSION_KEY_PREFIX + sessionId;
    }

    private String roundKey(String sessionId) {
        return ROUND_KEY_PREFIX + sessionId;
    }

    private void rolloverGlobalIfNewDay() {
        LocalDate today = LocalDate.now();
        if (!today.equals(globalDay)) {
            synchronized (this) {
                if (!today.equals(globalDay)) {
                    int consumed = globalConsumed.getAndSet(0);
                    globalDay = today;
                    log.info("全局 Token 日预算跨天清零: 前一日消耗 {} Token", consumed);
                }
            }
        }
    }

    /**
     * 原子检查并扣减三级预算（多实例推荐入口，防止并发超卖）
     */
    public boolean tryConsume(String sessionId, int tokens) {
        if (tokens <= 0) {
            return true;
        }
        if (redisTemplate != null) {
            try {
                Long res = redisTemplate.execute(
                        TRY_CONSUME_SCRIPT,
                        List.of(dailyKey(), sessionKey(sessionId), roundKey(sessionId)),
                        String.valueOf(tokens),
                        String.valueOf(globalBudget),
                        String.valueOf(perSessionBudget),
                        String.valueOf(perRoundBudget),
                        String.valueOf(DAILY_TTL_SECONDS),
                        String.valueOf(SESSION_TTL_SECONDS));
                if (res != null) {
                    if (res == 1L) {
                        return true;
                    }
                    log.warn("Redis Lua 预算校验未通过: session={}, tokens={}, code={}", sessionId, tokens, res);
                    return false;
                }
            } catch (Exception e) {
                log.warn("Redis Lua 预算执行失败，降级本地计数: {}", e.getMessage());
            }
        }
        synchronized (this) {
            if (!checkBudget(sessionId, tokens)) {
                return false;
            }
            if (getSessionConsumedLocal(sessionId) + tokens > perSessionBudget) {
                return false;
            }
            consumeLocal(sessionId, tokens);
            return true;
        }
    }

    /**
     * 消耗 Token（三级累加）
     */
    public void consume(String sessionId, int tokens) {
        if (tokens <= 0) {
            return;
        }
        if (redisTemplate != null) {
            try {
                redisTemplate.execute(
                        CONSUME_SCRIPT,
                        List.of(dailyKey(), sessionKey(sessionId), roundKey(sessionId)),
                        String.valueOf(tokens),
                        String.valueOf(DAILY_TTL_SECONDS),
                        String.valueOf(SESSION_TTL_SECONDS));
                return;
            } catch (Exception e) {
                log.warn("Redis 累加 Token 失败，降级本地计数: {}", e.getMessage());
            }
        }
        consumeLocal(sessionId, tokens);
    }

    private void consumeLocal(String sessionId, int tokens) {
        rolloverGlobalIfNewDay();
        globalConsumed.addAndGet(tokens);
        sessionConsumed.computeIfAbsent(sessionId, k -> new AtomicInteger(0)).addAndGet(tokens);
        roundConsumed.computeIfAbsent(sessionId, k -> new AtomicInteger(0)).addAndGet(tokens);
    }

    public BudgetStatus check(String sessionId) {
        int gUsed = getGlobalConsumed();
        if (gUsed >= globalBudget) {
            log.warn("全局 Token 日预算耗尽: {}/{}", gUsed, globalBudget);
            return BudgetStatus.GLOBAL_STOP;
        }
        int sUsed = getSessionConsumed(sessionId);
        if (sUsed >= perSessionBudget) {
            log.warn("会话 Token 预算耗尽: session={}, {}/{}", sessionId, sUsed, perSessionBudget);
            return BudgetStatus.SESSION_STOP;
        }
        return BudgetStatus.OK;
    }

    public void resetRound(String sessionId) {
        if (redisTemplate != null) {
            try {
                redisTemplate.delete(roundKey(sessionId));
            } catch (Exception e) {
                log.debug("Redis 重置轮次预算失败: {}", e.getMessage());
            }
        }
        AtomicInteger roundUsed = roundConsumed.get(sessionId);
        if (roundUsed != null) {
            roundUsed.set(0);
        }
    }

    public void clearSession(String sessionId) {
        if (redisTemplate != null) {
            try {
                redisTemplate.delete(List.of(sessionKey(sessionId), roundKey(sessionId)));
            } catch (Exception e) {
                log.debug("Redis 清理会话预算失败: {}", e.getMessage());
            }
        }
        sessionConsumed.remove(sessionId);
        roundConsumed.remove(sessionId);
    }

    public String summary(String sessionId) {
        return String.format(
                "Token 预算摘要 [session=%s]: 全局日 %d/%d, 会话 %d/%d, 本轮 %d/%d",
                sessionId,
                getGlobalConsumed(), globalBudget,
                getSessionConsumed(sessionId), perSessionBudget,
                getRoundConsumed(sessionId), perRoundBudget
        );
    }

    public int getRoundConsumed(String sessionId) {
        if (redisTemplate != null) {
            Integer val = getRedisInt(roundKey(sessionId));
            if (val != null) {
                return val;
            }
        }
        AtomicInteger roundUsed = roundConsumed.get(sessionId);
        return roundUsed == null ? 0 : roundUsed.get();
    }

    public int getSessionConsumed(String sessionId) {
        if (redisTemplate != null) {
            Integer val = getRedisInt(sessionKey(sessionId));
            if (val != null) {
                return val;
            }
        }
        return getSessionConsumedLocal(sessionId);
    }

    private int getSessionConsumedLocal(String sessionId) {
        AtomicInteger used = sessionConsumed.get(sessionId);
        return used == null ? 0 : used.get();
    }

    public int getGlobalConsumed() {
        if (redisTemplate != null) {
            Integer val = getRedisInt(dailyKey());
            if (val != null) {
                return val;
            }
        }
        rolloverGlobalIfNewDay();
        return globalConsumed.get();
    }

    private Integer getRedisInt(String key) {
        try {
            String raw = redisTemplate.opsForValue().get(key);
            return raw == null ? 0 : Integer.parseInt(raw);
        } catch (Exception e) {
            log.debug("Redis 读取预算失败，回退本地: key={}, err={}", key, e.getMessage());
            return null;
        }
    }

    public int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return text.length() / 4;
    }

    public boolean checkBudget(int tokens) {
        int gUsed = getGlobalConsumed();
        if (gUsed + tokens >= globalBudget) {
            log.warn("全局 Token 日预算不足: {}/{} + {}", gUsed, globalBudget, tokens);
            return false;
        }
        return true;
    }

    public boolean checkBudget(String sessionId, int tokens) {
        if (!checkBudget(tokens)) {
            return false;
        }
        int rUsed = getRoundConsumed(sessionId);
        if (rUsed + tokens >= perRoundBudget) {
            log.warn("轮次 Token 预算不足: session={}, {}/{} + {}",
                    sessionId, rUsed, perRoundBudget, tokens);
            return false;
        }
        return true;
    }

    public void recordUsage(int tokens) {
        if (tokens <= 0) {
            return;
        }
        if (redisTemplate != null) {
            try {
                redisTemplate.execute(
                        RECORD_GLOBAL_SCRIPT,
                        List.of(dailyKey()),
                        String.valueOf(tokens),
                        String.valueOf(DAILY_TTL_SECONDS));
                return;
            } catch (Exception e) {
                log.warn("Redis 记录全局 Token 失败，降级本地: {}", e.getMessage());
            }
        }
        rolloverGlobalIfNewDay();
        globalConsumed.addAndGet(tokens);
    }
}
