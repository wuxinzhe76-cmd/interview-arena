package com.charles.interview.arena.memory.service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.charles.interview.arena.common.ErrorCode;
import com.charles.interview.arena.exception.BusinessException;
import com.charles.interview.arena.mapper.QuestionMapper;
import com.charles.interview.arena.mapper.ReviewAttemptLogMapper;
import com.charles.interview.arena.mapper.UserMemoryCardMapper;
import com.charles.interview.arena.mapper.UserQuestionMasteryMapper;
import com.charles.interview.arena.memory.fsrs.FsrsCalculator;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewOutcome;
import com.charles.interview.arena.memory.mq.MemoryExtractEvent;
import com.charles.interview.arena.memory.mq.MemoryMqConfig;
import com.charles.interview.arena.model.entity.Question;
import com.charles.interview.arena.model.entity.ReviewAttemptLog;
import com.charles.interview.arena.model.entity.UserMemoryCard;
import com.charles.interview.arena.model.entity.UserQuestionMastery;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 记忆卡服务（第一期模块1核心）
 * <p>
 * 三种行为信号分级处理：
 * - 浏览心跳（弱）：Redis 累加真实停留秒数，达阈值只标记"候选学习项"，不建卡不进复习队列
 * - 点击已背诵（中）：立即建卡，首次验证复习强制排在 1 天内（声明与验证分离）
 * - 提交答案（强）：LLM 评分 → 评级映射 → FSRS 更新 → 写流水 → 发 MQ 异步抽取
 * <p>
 * 并发安全：FSRS 更新走 version 乐观锁条件 UPDATE，冲突重读重试（最多 3 次）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryCardService {

    private final UserMemoryCardMapper cardMapper;
    private final ReviewAttemptLogMapper attemptLogMapper;
    private final UserQuestionMasteryMapper masteryMapper;
    private final QuestionMapper questionMapper;
    private final StringRedisTemplate redis;
    private final org.springframework.kafka.core.KafkaTemplate<Object, Object> kafkaTemplate;

    /** 浏览候选阈值：真实停留 180 秒 */
    private static final int BROWSE_THRESHOLD_SECONDS = 180;
    private static final String BROWSE_KEY = "mem:browse:%d:%d";
    private static final String BROWSE_FIRED_KEY = "mem:browse:fired:%d:%d";
    private static final String CANDIDATE_KEY = "mem:candidate:%d:%d";

    // ==================== 信号 1：浏览心跳（弱信号，只标候选） ====================

    /**
     * 前端每 15s 上报一次真实停留秒数（页面可见时才计）
     *
     * @return 累计秒数 + 是否已成为候选学习项
     */
    public Map<String, Object> browseHeartbeat(Long userId, Long questionId, int seconds) {
        String key = BROWSE_KEY.formatted(userId, questionId);
        Long total = redis.opsForValue().increment(key, Math.max(0, seconds));
        redis.expire(key, Duration.ofHours(24));
        boolean candidate = Boolean.TRUE.equals(redis.hasKey(CANDIDATE_KEY.formatted(userId, questionId)));
        if (total != null && total >= BROWSE_THRESHOLD_SECONDS && !candidate) {
            // setIfAbsent 防重：同一题只触发一次候选标记
            Boolean first = redis.opsForValue().setIfAbsent(
                    BROWSE_FIRED_KEY.formatted(userId, questionId), "1", Duration.ofHours(24));
            if (Boolean.TRUE.equals(first)) {
                redis.opsForValue().set(CANDIDATE_KEY.formatted(userId, questionId), "1", Duration.ofDays(7));
                candidate = true;
                log.info("浏览候选标记: userId={}, questionId={}, 停留={}s", userId, questionId, total);
            }
        }
        return Map.of("totalSeconds", total == null ? 0 : total, "candidate", candidate);
    }

    // ==================== 信号 2：点击已背诵（中信号，建卡 + 1 天内验证） ====================

    /**
     * 自我声明"已背诵"：立即建复习卡，但首次验证复习强制排在 1 天内。
     * 已有复习记录的卡不重置曲线（声明不能覆盖客观复习历史）。
     */
    public UserMemoryCard markMemorized(Long userId, Long questionId) {
        Question question = requireQuestion(questionId);
        upsertMastery(userId, questionId);

        UserMemoryCard existing = findCard(userId, questionId);
        if (existing != null && existing.getReps() > 0) {
            return existing;
        }
        ReviewOutcome outcome = reviewCard(userId, questionId, 3, 0,
                "MARK_MEMORIZED", null, null, UUID.randomUUID().toString(),
                LocalDateTime.now().plusDays(1));
        log.info("已背诵建卡: userId={}, questionId={}, 首次验证={}", userId, questionId, outcome.nextReviewAt());
        return findCard(userId, questionId);
    }

    // ==================== 信号 3：提交答案（强信号，评分驱动 FSRS） ====================

    /**
     * 提交八股答案后的记忆更新（评分由调用方 AnswerScoreService 完成后传入）
     */
    public ReviewOutcome recordAnswerReview(Long userId, Long questionId, int rating,
                                            int durationSeconds, String userAnswer,
                                            String aiFeedback, String attemptId) {
        return reviewCard(userId, questionId, rating, durationSeconds,
                "SUBMIT_ANSWER", userAnswer, aiFeedback, attemptId, null);
    }

    /** 发送异步记忆抽取事件（ADD-only ES 管线入口，步骤4消费） */
    public void sendExtractEvent(String attemptId, Long userId, Question question, String userAnswer) {
        String standardPoints = question.getAnswer() != null
                ? question.getAnswer().substring(0, Math.min(2000, question.getAnswer().length()))
                : question.getTitle();
        MemoryExtractEvent event = new MemoryExtractEvent(attemptId, userId, question.getId(),
                question.getTitle(), standardPoints, userAnswer, LocalDateTime.now().toString());
        try {
            kafkaTemplate.send(MemoryMqConfig.EXTRACT_TOPIC, attemptId, event)
                    .whenComplete((result, ex) -> {
                        if (ex != null) {
                            log.warn("记忆抽取事件发送失败（不影响答题）: attemptId={}, err={}", attemptId, ex.getMessage());
                        }
                    });
        } catch (Exception e) {
            // MQ 不可用不阻断答题主流程；extracted_flag 保持 0，后续可补扫
            log.warn("记忆抽取事件发送失败（不影响答题）: attemptId={}, err={}", attemptId, e.getMessage());
        }
    }

    // ==================== FSRS 核心更新（乐观锁 + 流水） ====================

    /**
     * 计算 FSRS 新状态并条件更新卡片，成功后追加不可变流水。
     *
     * @param forceNextReviewAt 非空时覆盖算法排期（已背诵场景强制 1 天内验证）
     */
    public ReviewOutcome reviewCard(Long userId, Long questionId, int rating, int durationSeconds,
                                    String triggerSource, String userAnswer, String aiFeedback,
                                    String attemptId, LocalDateTime forceNextReviewAt) {
        LocalDateTime now = LocalDateTime.now();
        for (int attempt = 0; attempt < 3; attempt++) {
            UserMemoryCard card = getOrCreateCard(userId, questionId);
            var current = new FsrsCalculator.CardState(card.getState(), card.getStability(),
                    card.getDifficulty(), card.getReps(), card.getLapses(), card.getLastReviewAt());
            var result = FsrsCalculator.review(current, rating, now);
            LocalDateTime next = forceNextReviewAt != null ? forceNextReviewAt : result.nextReviewAt();

            int expectedVersion = card.getVersion();
            card.setState(result.state());
            card.setStability(result.stability());
            card.setDifficulty(result.difficulty());
            card.setReps(result.reps());
            card.setLapses(result.lapses());
            card.setLastRating(rating);
            card.setLastReviewAt(now);
            card.setNextReviewAt(next);
            int rows = cardMapper.updateByVersion(card, expectedVersion, Math.max(0, durationSeconds));
            if (rows == 1) {
                ReviewAttemptLog logRow = new ReviewAttemptLog();
                logRow.setAttemptId(attemptId);
                logRow.setUserId(userId);
                logRow.setQuestionId(questionId);
                logRow.setTriggerSource(triggerSource);
                logRow.setUserAnswer(userAnswer);
                logRow.setAiFeedback(aiFeedback);
                logRow.setRating(rating);
                logRow.setDurationSeconds(Math.max(0, durationSeconds));
                logRow.setStabilityAfter(result.stability());
                logRow.setExtractedFlag(0);
                attemptLogMapper.insert(logRow);
                return new ReviewOutcome(result.state(), result.stability(), result.difficulty(),
                        result.intervalDays(), next, attemptId);
            }
            log.warn("FSRS 乐观锁冲突，重试: userId={}, questionId={}, attempt={}", userId, questionId, attempt + 1);
        }
        throw new BusinessException(ErrorCode.OPERATION_ERROR, "复习更新冲突，请重试");
    }

    // ==================== 查询：今日复习 / 卡片详情 / 统计 / 热力图 ====================

    /** 今日到期复习列表（逾期优先，按到期时间升序） */
    public List<UserMemoryCard> dueCards(Long userId, int limit) {
        return cardMapper.selectList(new QueryWrapper<UserMemoryCard>()
                .eq("user_id", userId)
                .le("next_review_at", LocalDateTime.now())
                .orderByAsc("next_review_at")
                .last("LIMIT " + Math.min(limit, 200)));
    }

    public UserMemoryCard findCard(Long userId, Long questionId) {
        return cardMapper.selectOne(new QueryWrapper<UserMemoryCard>()
                .eq("user_id", userId).eq("question_id", questionId));
    }

    /** 单题记忆曲线（未来 30 天留存率坐标）+ 最近 10 次复习流水 + 最近 5 次提交全文（含 AI 点评） */
    public Map<String, Object> cardDetail(Long userId, Long questionId) {
        UserMemoryCard card = findCard(userId, questionId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("card", card);
        result.put("curve", card == null ? List.of()
                : FsrsCalculator.generateCurvePoints(card.getStability(), 30));
        result.put("recentLogs", attemptLogMapper.selectList(new QueryWrapper<ReviewAttemptLog>()
                .eq("user_id", userId).eq("question_id", questionId)
                .orderByDesc("created_at").last("LIMIT 10")));
        // 历史作答回看：只取提交答案的流水（含答案原文 + AI 点评），最近 5 次
        result.put("submitLogs", attemptLogMapper.selectList(new QueryWrapper<ReviewAttemptLog>()
                .eq("user_id", userId).eq("question_id", questionId)
                .eq("trigger_source", "SUBMIT_ANSWER")
                .orderByDesc("created_at").last("LIMIT 5")));
        return result;
    }

    /** 今日统计：复习数 / 连续天数 / 累计时长 / 近 7 日评级趋势 */
    public Map<String, Object> stats(Long userId) {
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        Long todayCount = attemptLogMapper.selectCount(new QueryWrapper<ReviewAttemptLog>()
                .eq("user_id", userId).ge("created_at", todayStart));

        // 连续天数：取近 400 天流水日期去重，从今天（或昨天）往回数连续段
        List<ReviewAttemptLog> logs = attemptLogMapper.selectList(new QueryWrapper<ReviewAttemptLog>()
                .select("created_at")
                .eq("user_id", userId)
                .ge("created_at", LocalDateTime.now().minusDays(400)));
        java.util.Set<LocalDate> days = new java.util.HashSet<>();
        for (ReviewAttemptLog l : logs) {
            days.add(l.getCreatedAt().toLocalDate());
        }
        LocalDate cursor = days.contains(LocalDate.now()) ? LocalDate.now() : LocalDate.now().minusDays(1);
        int streak = 0;
        while (days.contains(cursor)) {
            streak++;
            cursor = cursor.minusDays(1);
        }

        // 累计时长：卡片表汇总
        List<UserMemoryCard> cards = cardMapper.selectList(new QueryWrapper<UserMemoryCard>()
                .select("total_review_seconds").eq("user_id", userId));
        long totalSeconds = cards.stream().mapToLong(c -> c.getTotalReviewSeconds() == null ? 0 : c.getTotalReviewSeconds()).sum();

        // 近 7 日评级趋势（每日平均评级 + 次数）
        Map<LocalDate, List<Integer>> byDay = new TreeMap<>();
        LocalDateTime weekAgo = LocalDate.now().minusDays(6).atStartOfDay();
        for (ReviewAttemptLog l : attemptLogMapper.selectList(new QueryWrapper<ReviewAttemptLog>()
                .eq("user_id", userId).ge("created_at", weekAgo))) {
            byDay.computeIfAbsent(l.getCreatedAt().toLocalDate(), k -> new ArrayList<>()).add(l.getRating());
        }
        List<Map<String, Object>> trend = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            LocalDate day = LocalDate.now().minusDays(6 - i);
            List<Integer> ratings = byDay.getOrDefault(day, List.of());
            double avg = ratings.stream().mapToInt(Integer::intValue).average().orElse(0);
            trend.add(Map.of("date", day.toString(), "count", ratings.size(),
                    "avgRating", Math.round(avg * 100) / 100.0));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("todayCount", todayCount);
        result.put("streakDays", streak);
        result.put("totalSeconds", totalSeconds);
        result.put("last7Trend", trend);
        return result;
    }

    /** GitHub 式复习热力图：近 N 天每日复习次数 */
    public List<Map<String, Object>> heatmap(Long userId, int days) {
        int span = Math.min(Math.max(days, 7), 400);
        LocalDateTime start = LocalDate.now().minusDays(span - 1).atStartOfDay();
        Map<LocalDate, Integer> counts = new TreeMap<>();
        for (ReviewAttemptLog l : attemptLogMapper.selectList(new QueryWrapper<ReviewAttemptLog>()
                .select("created_at").eq("user_id", userId).ge("created_at", start))) {
            counts.merge(l.getCreatedAt().toLocalDate(), 1, Integer::sum);
        }
        List<Map<String, Object> > result = new ArrayList<>();
        for (int i = 0; i < span; i++) {
            LocalDate day = LocalDate.now().minusDays(span - 1 - i);
            result.add(Map.of("date", day.toString(), "count", counts.getOrDefault(day, 0)));
        }
        return result;
    }

    // ==================== 内部工具 ====================

    private UserMemoryCard getOrCreateCard(Long userId, Long questionId) {
        UserMemoryCard card = findCard(userId, questionId);
        if (card != null) {
            return card;
        }
        Question question = requireQuestion(questionId);
        card = new UserMemoryCard();
        card.setUserId(userId);
        card.setQuestionId(questionId);
        card.setTopicTag(topicTagOf(question));
        card.setState(0);
        card.setStability(0.0);
        card.setDifficulty(5.0);
        card.setReps(0);
        card.setLapses(0);
        card.setNextReviewAt(LocalDateTime.now());
        card.setTotalReviewSeconds(0);
        card.setVersion(0);
        try {
            cardMapper.insert(card);
        } catch (DuplicateKeyException e) {
            // 并发建卡：唯一键冲突说明别人已建，重读即可
            card = findCard(userId, questionId);
        }
        return card;
    }

    private Question requireQuestion(Long questionId) {
        Question question = questionMapper.selectById(questionId);
        if (question == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "题目不存在");
        }
        return question;
    }

    private String topicTagOf(Question question) {
        if (question.getTags() != null && !question.getTags().isEmpty()) {
            return question.getTags().get(0);
        }
        return question.getType() != null ? question.getType() : "未分类";
    }

    /** 兼容旧"已掌握"标记：upsert user_question_mastery */
    private void upsertMastery(Long userId, Long questionId) {
        UserQuestionMastery mastery = masteryMapper.selectOne(new QueryWrapper<UserQuestionMastery>()
                .eq("user_id", userId).eq("question_id", questionId));
        if (mastery == null) {
            mastery = new UserQuestionMastery();
            mastery.setUserId(userId);
            mastery.setQuestionId(questionId);
            mastery.setStatus("MASTERED");
            masteryMapper.insert(mastery);
        } else if (!"MASTERED".equals(mastery.getStatus())) {
            mastery.setStatus("MASTERED");
            masteryMapper.updateById(mastery);
        }
    }
}
