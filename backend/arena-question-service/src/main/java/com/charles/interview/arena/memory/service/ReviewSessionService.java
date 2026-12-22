package com.charles.interview.arena.memory.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.charles.interview.arena.common.ErrorCode;
import com.charles.interview.arena.exception.ThrowUtils;
import com.charles.interview.arena.mapper.QuestionMapper;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewOutcome;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewSessionAnswerVO;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewSessionQuestionVO;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewSessionStartVO;
import com.charles.interview.arena.memory.model.MemoryDtos.SubmitAnswerResult;
import com.charles.interview.arena.memory.observation.MemoryObservationRetriever;
import com.charles.interview.arena.memory.observation.ReviewPromptAssembler;
import com.charles.interview.arena.memory.observation.TimelineObservation;
import com.charles.interview.arena.model.entity.Question;
import com.charles.interview.arena.model.entity.UserMemoryCard;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;

/**
 * 复习 Agent 连续会话服务（产品演进规划 · 第一期里程碑 B）
 * <p>
 * 确定性流水线（非自由 ReAct）：
 * <pre>
 * 选题（FSRS 逾期优先） -> 检索历史盲区时间线 -> RAG/LLM 变式提问（防背位置）
 *   -> 用户作答 -> AnswerScoreService 客观评分 -> FSRS 间隔更新 + 写流水 + Kafka 抽取
 *   -> 自动推进下一题，全部完成后返回会话总结
 * </pre>
 */
@Slf4j
@Service
public class ReviewSessionService {

    private static final String SESSION_KEY_PREFIX = "mem:review:session:";
    private static final Duration SESSION_TTL = Duration.ofHours(2);

    private final MemoryCardService cardService;
    private final AnswerScoreService scoreService;
    private final QuestionMapper questionMapper;
    private final MemoryObservationRetriever observationRetriever;
    private final ReviewPromptAssembler promptAssembler;
    private final ChatClient reviewChatClient;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    /** Redis 不可用/单测场景下的内存会话兜底 */
    private final Map<String, ReviewSessionState> localFallback = new ConcurrentHashMap<>();

    public ReviewSessionService(
            MemoryCardService cardService,
            AnswerScoreService scoreService,
            QuestionMapper questionMapper,
            MemoryObservationRetriever observationRetriever,
            ReviewPromptAssembler promptAssembler,
            @Qualifier("memoryScoreChatClient") ChatClient reviewChatClient,
            StringRedisTemplate redis,
            ObjectMapper objectMapper) {
        this.cardService = cardService;
        this.scoreService = scoreService;
        this.questionMapper = questionMapper;
        this.observationRetriever = observationRetriever;
        this.promptAssembler = promptAssembler;
        this.reviewChatClient = reviewChatClient;
        this.redis = redis;
        this.objectMapper = objectMapper;
    }

    /**
     * 启动今日复习会话：取到期卡片（逾期自然排前），生成第 1 题变式提问
     */
    public ReviewSessionStartVO startSession(Long userId, Integer limit) {
        int batchSize = (limit == null || limit <= 0) ? 10 : Math.min(limit, 30);
        List<UserMemoryCard> dueCards = cardService.dueCards(userId, batchSize);
        if (dueCards == null || dueCards.isEmpty()) {
            return new ReviewSessionStartVO(null, 0, null, true);
        }

        List<Long> qIds = dueCards.stream().map(UserMemoryCard::getQuestionId).toList();
        String sessionId = UUID.randomUUID().toString().replace("-", "");

        ReviewSessionState state = new ReviewSessionState();
        state.setSessionId(sessionId);
        state.setUserId(userId);
        state.setQuestionIds(new ArrayList<>(qIds));
        state.setCurrentIndex(0);
        state.setScores(new ArrayList<>());

        ReviewSessionQuestionVO firstQ = buildVariantQuestion(userId, qIds.get(0), 0, qIds.size());
        state.setCurrentVariantPrompt(firstQ.variantPrompt());
        saveState(state);

        log.info("复习 Agent 会话启动: sessionId={}, userId={}, total={}", sessionId, userId, qIds.size());
        return new ReviewSessionStartVO(sessionId, qIds.size(), firstQ, false);
    }

    /**
     * 提交当前复习题回答 -> AI 评分 -> FSRS 更新 -> 自动推送下一题变式提问
     */
    public ReviewSessionAnswerVO submitAnswer(Long userId, String sessionId, String answer, Integer durationSeconds) {
        ReviewSessionState state = loadState(sessionId);
        ThrowUtils.throwIf(state == null, ErrorCode.NOT_FOUND_ERROR, "复习会话不存在或已过期");
        ThrowUtils.throwIf(!userId.equals(state.getUserId()), ErrorCode.NO_AUTH_ERROR, "无权操作该复习会话");
        ThrowUtils.throwIf(state.getCurrentIndex() >= state.getQuestionIds().size(),
                ErrorCode.OPERATION_ERROR, "本次复习会话已完成");

        Long questionId = state.getQuestionIds().get(state.getCurrentIndex());
        Question question = questionMapper.selectById(questionId);
        ThrowUtils.throwIf(question == null, ErrorCode.NOT_FOUND_ERROR, "当前复习题目不存在");

        // 1. 客观评分 + 评级映射
        AnswerScoreService.ScoreResult scoreResult = scoreService.score(question, answer);
        int rating = AnswerScoreService.mapRating(scoreResult.score());

        // 2. 更新 FSRS 卡片与不可变流水
        String attemptId = UUID.randomUUID().toString();
        int duration = durationSeconds == null ? 0 : Math.max(0, durationSeconds);
        ReviewOutcome outcome = cardService.recordAnswerReview(
                userId, questionId, rating, duration, answer, scoreResult.feedback(), attemptId);
        cardService.sendExtractEvent(attemptId, userId, question, answer);

        SubmitAnswerResult evalVo = new SubmitAnswerResult(
                attemptId, scoreResult.score(), rating, scoreResult.feedback(),
                scoreResult.hitPoints(), scoreResult.missingPoints(),
                outcome.intervalDays(), outcome.nextReviewAt(), outcome.stability());

        // 3. 推进会话状态
        state.getScores().add(scoreResult.score());
        int nextIndex = state.getCurrentIndex() + 1;
        state.setCurrentIndex(nextIndex);

        int total = state.getQuestionIds().size();
        double avgScore = state.getScores().stream().mapToInt(Integer::intValue).average().orElse(0.0);
        boolean completed = nextIndex >= total;

        ReviewSessionQuestionVO nextQuestion = null;
        if (!completed) {
            nextQuestion = buildVariantQuestion(userId, state.getQuestionIds().get(nextIndex), nextIndex, total);
            state.setCurrentVariantPrompt(nextQuestion.variantPrompt());
            saveState(state);
        } else {
            state.setCurrentVariantPrompt(null);
            saveState(state);
        }

        return new ReviewSessionAnswerVO(
                sessionId, evalVo, completed, state.getScores().size(), total,
                Math.round(avgScore * 10.0) / 10.0, nextQuestion);
    }

    /**
     * 查询当前复习会话进度
     */
    public ReviewSessionStartVO getSession(Long userId, String sessionId) {
        ReviewSessionState state = loadState(sessionId);
        ThrowUtils.throwIf(state == null, ErrorCode.NOT_FOUND_ERROR, "复习会话不存在或已过期");
        ThrowUtils.throwIf(!userId.equals(state.getUserId()), ErrorCode.NO_AUTH_ERROR, "无权查看该复习会话");

        int total = state.getQuestionIds().size();
        if (state.getCurrentIndex() >= total) {
            return new ReviewSessionStartVO(sessionId, total, null, true);
        }
        Long qid = state.getQuestionIds().get(state.getCurrentIndex());
        Question q = questionMapper.selectById(qid);
        String title = q != null ? q.getTitle() : "题目已删除";
        String prompt = state.getCurrentVariantPrompt() != null
                ? state.getCurrentVariantPrompt()
                : fallbackVariantPrompt(title);
        return new ReviewSessionStartVO(
                sessionId, total,
                new ReviewSessionQuestionVO(qid, title, prompt, state.getCurrentIndex() + 1, total),
                false);
    }

    /**
     * 基于历史记忆时间线 + ReviewPromptAssembler 生成变式提问（防机械背诵原题干；失败降级原题干）
     */
    private ReviewSessionQuestionVO buildVariantQuestion(Long userId, Long questionId, int zeroBasedIdx, int total) {
        Question question = questionMapper.selectById(questionId);
        if (question == null) {
            return new ReviewSessionQuestionVO(questionId, "题目已删除", "请简述该知识点的核心原理。", zeroBasedIdx + 1, total);
        }
        String variant = generateVariantPrompt(userId, question);
        return new ReviewSessionQuestionVO(questionId, question.getTitle(), variant, zeroBasedIdx + 1, total);
    }

    private String generateVariantPrompt(Long userId, Question question) {
        if (reviewChatClient == null) {
            return fallbackVariantPrompt(question.getTitle());
        }
        try {
            List<TimelineObservation> observations = observationRetriever != null
                    ? observationRetriever.recall(userId, question.getTitle(), 2, 6)
                    : List.of();
            List<Message> messages = new ArrayList<>(promptAssembler.assemble(
                    null, question, observations, null, null));
            messages.add(new UserMessage(
                    "请基于以上锚定题目和历史盲区，为候选人出一道**变式场景问法**（60~120字，不要透露任何答案要点，只输出一个清晰的问题）。"));
            String content = reviewChatClient.prompt()
                    .messages(messages)
                    .call()
                    .content();
            if (content != null && !content.isBlank()) {
                return content.trim();
            }
        } catch (Exception e) {
            log.warn("变式提问生成降级为原题干: questionId={}, err={}", question.getId(), e.getMessage());
        }
        return fallbackVariantPrompt(question.getTitle());
    }

    private String fallbackVariantPrompt(String title) {
        return "请结合底层原理与实际业务场景，系统阐述：「" + title + "」";
    }

    private void saveState(ReviewSessionState state) {
        if (redis != null) {
            try {
                redis.opsForValue().set(
                        SESSION_KEY_PREFIX + state.getSessionId(),
                        objectMapper.writeValueAsString(state),
                        SESSION_TTL);
                return;
            } catch (Exception e) {
                log.debug("Redis 保存复习会话降级内存: {}", e.getMessage());
            }
        }
        localFallback.put(state.getSessionId(), state);
    }

    private ReviewSessionState loadState(String sessionId) {
        if (redis != null) {
            try {
                String json = redis.opsForValue().get(SESSION_KEY_PREFIX + sessionId);
                if (json != null && !json.isBlank()) {
                    return objectMapper.readValue(json, ReviewSessionState.class);
                }
            } catch (Exception e) {
                log.debug("Redis 读取复习会话降级内存: {}", e.getMessage());
            }
        }
        return localFallback.get(sessionId);
    }

    @Data
    public static class ReviewSessionState {
        private String sessionId;
        private Long userId;
        private List<Long> questionIds;
        private int currentIndex;
        private List<Integer> scores;
        private String currentVariantPrompt;
    }
}
