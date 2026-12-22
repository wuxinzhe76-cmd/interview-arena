package com.charles.interview.arena.agent.orchestration.interviewer;

import java.time.Duration;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 面试会话分布式互斥锁（Redis SET NX PX + Lua 安全释放，故障降级本地 ReentrantLock）
 * <p>
 * 防止多实例部署下同一会话双击提交回答、并发结束面试导致的 check-then-act 竞态。
 * Lua 释放脚本校验锁持有者 token，避免超时后误删他人持有的锁。
 */
@Slf4j
@Component
public class DistributedSessionLock {

    private static final String LOCK_PREFIX = "arena:lock:interview:session:";
    private static final Duration LOCK_LEASE = Duration.ofSeconds(30);

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            else
                return 0
            end
            """,
            Long.class);

    private final StringRedisTemplate redisTemplate;
    private final ConcurrentHashMap<Long, ReentrantLock> localLocks = new ConcurrentHashMap<>();

    public DistributedSessionLock(ObjectProvider<StringRedisTemplate> redisProvider) {
        this(redisProvider != null ? redisProvider.getIfAvailable() : null);
    }

    public DistributedSessionLock(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 尝试获取会话锁，返回锁句柄（null 表示获取失败）
     */
    public LockHandle tryLock(Long sessionId, long waitMillis) {
        if (redisTemplate != null) {
            String key = LOCK_PREFIX + sessionId;
            String token = UUID.randomUUID().toString();
            long deadline = System.currentTimeMillis() + Math.max(waitMillis, 0);
            try {
                do {
                    Boolean ok = redisTemplate.opsForValue().setIfAbsent(key, token, LOCK_LEASE);
                    if (Boolean.TRUE.equals(ok)) {
                        return new LockHandle(sessionId, token, null);
                    }
                    if (System.currentTimeMillis() >= deadline) {
                        return null;
                    }
                    Thread.sleep(50);
                } while (System.currentTimeMillis() < deadline);
                return null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (Exception e) {
                log.warn("Redis 分布式锁异常，降级本地 ReentrantLock: sessionId={}, err={}", sessionId, e.getMessage());
            }
        }

        ReentrantLock local = localLocks.computeIfAbsent(sessionId, k -> new ReentrantLock());
        try {
            if (local.tryLock(Math.max(waitMillis, 0), TimeUnit.MILLISECONDS)) {
                return new LockHandle(sessionId, null, local);
            }
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /**
     * 安全释放锁（Redis 走 Lua 校验 token；本地走 ReentrantLock.unlock）
     */
    public void unlock(LockHandle handle) {
        if (handle == null) {
            return;
        }
        if (handle.redisToken() != null && redisTemplate != null) {
            try {
                redisTemplate.execute(
                        UNLOCK_SCRIPT,
                        Collections.singletonList(LOCK_PREFIX + handle.sessionId()),
                        handle.redisToken());
            } catch (Exception e) {
                log.warn("Redis 分布式锁释放失败: sessionId={}, err={}", handle.sessionId(), e.getMessage());
            }
        } else if (handle.localLock() != null && handle.localLock().isHeldByCurrentThread()) {
            handle.localLock().unlock();
        }
    }

    public void cleanupLocal(Long sessionId) {
        localLocks.remove(sessionId);
    }

    public record LockHandle(Long sessionId, String redisToken, ReentrantLock localLock) {}
}
