package com.charles.interview.arena.agent.harness.common;

import lombok.extern.slf4j.Slf4j;

import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Token 预算管理器（Token Budget）
 * <p>
 * 关联 Harness 层：L5 资源管理层
 * 关联八股题号：Day04 #8 上下文、Day05 Token 预算与成本控制
 * <p>
 * 核心职责：
 * 三级 Token 预算控制，防止单次会话或单轮对话消耗过多 Token 导致成本失控：
 * <pre>
 * ┌─────────────────┬───────────┬──────────────────────────────────────────┐
 * │ 预算级别         │ 默认值     │ 说明                                      │
 * ├─────────────────┼───────────┼──────────────────────────────────────────┤
 * │ perRoundBudget   │ 5,000     │ 每会话每轮预算，每轮开始 resetRound 清零    │
 * │ perSessionBudget │ 20,000    │ 每个会话预算，会话结束 clearSession 清理    │
 * │ globalBudget     │ 100,000   │ 全局日预算，跨天自动清零（成本护栏）        │
 * └─────────────────┴───────────┴──────────────────────────────────────────┘
 * </pre>
 * <p>
 * 修复记录（2026-12-14）：
 * 1. 全局预算改为"日预算"，跨天自动清零——旧实现永不重置，耗尽后所有会话永久停摆；
 * 2. 轮次预算按会话隔离——旧实现全局共享一个轮次计数器且从不重置，
 *    累计消耗超过 perRoundBudget 后 checkBudget 对所有会话永远返回 false；
 * 3. 新增 clearSession，会话结束时释放计数，防止内存泄漏。
 *
 * <pre>
 * 使用示例：
 *   budget.resetRound("session-001");          // 每轮开始清零本轮预算
 *   budget.consume("session-001", 1500);       // 消耗 1500 Token
 *   BudgetStatus status = budget.check("session-001");
 *   budget.clearSession("session-001");        // 会话结束清理
 * </pre>
 */
@Slf4j
public class TokenBudget {

    /**
     * 预算状态枚举
     */
    public enum BudgetStatus {
        /** 预算充足，可以继续 */
        OK,
        /** 会话预算耗尽，终止当前会话 */
        SESSION_STOP,
        /** 全局日预算耗尽，当日停止所有会话（次日自动恢复） */
        GLOBAL_STOP
    }

    /** 全局日 Token 预算 */
    private final int globalBudget;

    /** 每个会话的 Token 预算 */
    private final int perSessionBudget;

    /** 每轮对话的 Token 预算 */
    private final int perRoundBudget;

    /** 全局（当日）已消耗 Token 数 */
    private final AtomicInteger globalConsumed = new AtomicInteger(0);

    /** 全局预算对应的日期，跨天时清零 globalConsumed */
    private volatile LocalDate globalDay = LocalDate.now();

    /** 每个会话已消耗 Token 数（sessionId -> consumed） */
    private final Map<String, AtomicInteger> sessionConsumed = new ConcurrentHashMap<>();

    /** 每个会话当前轮次已消耗 Token 数（sessionId -> consumed） */
    private final Map<String, AtomicInteger> roundConsumed = new ConcurrentHashMap<>();

    /**
     * 构造 Token 预算管理器
     *
     * @param globalBudget     全局日预算（默认 100000）
     * @param perSessionBudget 每会话预算（默认 20000）
     * @param perRoundBudget   每轮预算（默认 5000）
     */
    public TokenBudget(int globalBudget, int perSessionBudget, int perRoundBudget) {
        this.globalBudget = globalBudget;
        this.perSessionBudget = perSessionBudget;
        this.perRoundBudget = perRoundBudget;
        log.info("Token 预算初始化: globalDaily={}, perSession={}, perRound={}",
                globalBudget, perSessionBudget, perRoundBudget);
    }

    /**
     * 默认构造：globalBudget=100000, perSessionBudget=20000, perRoundBudget=5000
     */
    public TokenBudget() {
        this(100000, 20000, 5000);
    }

    /**
     * 跨天清零全局预算（双重检查，避免并发重复清零）
     */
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
     * 消耗 Token
     * <p>
     * 在三个级别（全局日、会话、本会话本轮）同时累加消耗量。
     *
     * @param sessionId 会话 ID
     * @param tokens    消耗的 Token 数
     */
    public void consume(String sessionId, int tokens) {
        rolloverGlobalIfNewDay();
        globalConsumed.addAndGet(tokens);
        sessionConsumed.computeIfAbsent(sessionId, k -> new AtomicInteger(0)).addAndGet(tokens);
        roundConsumed.computeIfAbsent(sessionId, k -> new AtomicInteger(0)).addAndGet(tokens);
        log.debug("Token 消耗: session={}, tokens={}, roundTotal={}, sessionTotal={}, globalTotal={}",
                sessionId, tokens, getRoundConsumed(sessionId),
                sessionConsumed.get(sessionId).get(), globalConsumed.get());
    }

    /**
     * 检查是否超预算
     * <p>
     * 检查顺序：全局日 -> 会话。一旦某级别超预算，立即返回对应状态。
     *
     * @param sessionId 会话 ID
     * @return 预算状态（OK / SESSION_STOP / GLOBAL_STOP）
     */
    public BudgetStatus check(String sessionId) {
        rolloverGlobalIfNewDay();
        // 全局日预算检查（最高优先级）
        if (globalConsumed.get() >= globalBudget) {
            log.warn("全局 Token 日预算耗尽: {}/{}", globalConsumed.get(), globalBudget);
            return BudgetStatus.GLOBAL_STOP;
        }

        // 会话预算检查
        AtomicInteger sessionUsed = sessionConsumed.get(sessionId);
        if (sessionUsed != null && sessionUsed.get() >= perSessionBudget) {
            log.warn("会话 Token 预算耗尽: session={}, {}/{}", sessionId, sessionUsed.get(), perSessionBudget);
            return BudgetStatus.SESSION_STOP;
        }

        return BudgetStatus.OK;
    }

    /**
     * 每轮开始重置指定会话的轮次预算
     * <p>
     * 只清零该会话的本轮消耗，不影响会话累计和全局日消耗。
     * 应在每轮 Agent 对话开始时调用（一次用户回答提交 = 一轮）。
     *
     * @param sessionId 会话 ID
     */
    public void resetRound(String sessionId) {
        AtomicInteger roundUsed = roundConsumed.get(sessionId);
        if (roundUsed != null) {
            int consumed = roundUsed.getAndSet(0);
            log.debug("轮次预算重置: session={}, 上轮消耗 {} Token", sessionId, consumed);
        }
    }

    /**
     * 会话结束清理：释放该会话的累计与轮次计数，防止内存泄漏
     *
     * @param sessionId 会话 ID
     */
    public void clearSession(String sessionId) {
        sessionConsumed.remove(sessionId);
        roundConsumed.remove(sessionId);
        log.debug("Token 预算已清理 session: {}", sessionId);
    }

    /**
     * 返回指定会话的预算摘要
     *
     * @param sessionId 会话 ID
     * @return 预算摘要字符串
     */
    public String summary(String sessionId) {
        AtomicInteger sessionUsed = sessionConsumed.getOrDefault(sessionId, new AtomicInteger(0));
        return String.format(
                "Token 预算摘要 [session=%s]: 全局日 %d/%d, 会话 %d/%d, 本轮 %d/%d",
                sessionId,
                globalConsumed.get(), globalBudget,
                sessionUsed.get(), perSessionBudget,
                getRoundConsumed(sessionId), perRoundBudget
        );
    }

    /**
     * 获取指定会话当前轮次已消耗的 Token 数
     *
     * @param sessionId 会话 ID
     * @return 本轮已消耗 Token 数
     */
    public int getRoundConsumed(String sessionId) {
        AtomicInteger roundUsed = roundConsumed.get(sessionId);
        return roundUsed == null ? 0 : roundUsed.get();
    }

    /**
     * 获取全局（当日）已消耗的 Token 数
     *
     * @return 全局已消耗 Token 数
     */
    public int getGlobalConsumed() {
        rolloverGlobalIfNewDay();
        return globalConsumed.get();
    }

    /**
     * 估算文本的 Token 数（粗略估算：字符数 / 4）
     * <p>
     * 中文约 1 字 = 1~2 Token，英文约 4 字符 = 1 Token，
     * 取折中值字符数 / 4 作为粗略估算。
     *
     * @param text 输入文本
     * @return 估算的 Token 数
     */
    public int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return text.length() / 4;
    }

    /**
     * 检查全局日预算是否足够（无会话上下文的调用方使用，如 LlmInvoker）
     *
     * @param tokens 需要消耗的 Token 数
     * @return true 表示预算充足
     */
    public boolean checkBudget(int tokens) {
        rolloverGlobalIfNewDay();
        if (globalConsumed.get() + tokens >= globalBudget) {
            log.warn("全局 Token 日预算不足: {}/{} + {}", globalConsumed.get(), globalBudget, tokens);
            return false;
        }
        return true;
    }

    /**
     * 检查全局日预算 + 指定会话本轮预算是否足够
     *
     * @param sessionId 会话 ID
     * @param tokens    需要消耗的 Token 数
     * @return true 表示预算充足
     */
    public boolean checkBudget(String sessionId, int tokens) {
        if (!checkBudget(tokens)) {
            return false;
        }
        if (getRoundConsumed(sessionId) + tokens >= perRoundBudget) {
            log.warn("轮次 Token 预算不足: session={}, {}/{} + {}",
                    sessionId, getRoundConsumed(sessionId), perRoundBudget, tokens);
            return false;
        }
        return true;
    }

    /**
     * 记录 Token 消耗到全局日预算（无会话上下文的调用方使用，如 LlmInvoker）
     *
     * @param tokens 消耗的 Token 数
     */
    public void recordUsage(int tokens) {
        rolloverGlobalIfNewDay();
        globalConsumed.addAndGet(tokens);
        log.debug("Token 记录: tokens={}, globalTotal={}", tokens, globalConsumed.get());
    }
}