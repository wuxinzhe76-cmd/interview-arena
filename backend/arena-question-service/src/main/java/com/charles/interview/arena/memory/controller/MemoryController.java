package com.charles.interview.arena.memory.controller;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.charles.interview.arena.common.BaseResponse;
import com.charles.interview.arena.common.ErrorCode;
import com.charles.interview.arena.common.ResultUtils;
import com.charles.interview.arena.exception.ThrowUtils;
import com.charles.interview.arena.mapper.QuestionMapper;
import com.charles.interview.arena.memory.model.MemoryDtos.BrowseRequest;
import com.charles.interview.arena.memory.model.MemoryDtos.MemorizedRequest;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewOutcome;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewSessionAnswerRequest;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewSessionAnswerVO;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewSessionStartRequest;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewSessionStartVO;
import com.charles.interview.arena.memory.model.MemoryDtos.ScheduleConfigRequest;
import com.charles.interview.arena.memory.model.MemoryDtos.SubmitAnswerRequest;
import com.charles.interview.arena.memory.model.MemoryDtos.SubmitAnswerResult;
import com.charles.interview.arena.memory.model.MemoryDtos.TodayReviewItem;
import com.charles.interview.arena.memory.schedule.ReviewReminderScheduler;
import com.charles.interview.arena.memory.service.AnswerScoreService;
import com.charles.interview.arena.memory.service.MemoryCardService;
import com.charles.interview.arena.memory.service.ReviewSessionService;
import com.charles.interview.arena.model.entity.Question;
import com.charles.interview.arena.model.entity.UserMemoryCard;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 学习行为记忆 API（第一期模块1）
 * <p>
 * 三信号入口 + 今日复习 + 记忆曲线 + 统计/热力图 + 每日提醒配置。
 * 全部需登录（JwtInterceptor 注入 userId）。
 */
@Slf4j
@RestController
@RequestMapping("/api/memory")
@RequiredArgsConstructor
public class MemoryController {

    private final MemoryCardService cardService;
    private final AnswerScoreService scoreService;
    private final ReviewSessionService reviewSessionService;
    private final QuestionMapper questionMapper;
    private final StringRedisTemplate redis;
    private final ReviewReminderScheduler reminderScheduler;

    // ==================== 三种行为信号 ====================

    /** 信号1（弱）：浏览心跳，前端每 15s 上报真实停留秒数 */
    @PostMapping("/browse/heartbeat")
    public BaseResponse<Map<String, Object>> browseHeartbeat(@RequestBody BrowseRequest req,
                                                             HttpServletRequest request) {
        Long userId = userId(request);
        ThrowUtils.throwIf(req.questionId() == null, ErrorCode.PARAMS_ERROR, "questionId 必填");
        int seconds = req.seconds() == null ? 15 : req.seconds();
        return ResultUtils.success(cardService.browseHeartbeat(userId, req.questionId(), seconds));
    }

    /** 信号2（中）：点击已背诵，建卡 + 1 天内首次验证复习 */
    @PostMapping("/memorized")
    public BaseResponse<UserMemoryCard> markMemorized(@RequestBody MemorizedRequest req,
                                                      HttpServletRequest request) {
        Long userId = userId(request);
        ThrowUtils.throwIf(req.questionId() == null, ErrorCode.PARAMS_ERROR, "questionId 必填");
        return ResultUtils.success(cardService.markMemorized(userId, req.questionId()));
    }

    /** 信号3（强）：提交八股答案 → AI 评分点评 → FSRS 排期 → 异步记忆抽取 */
    @PostMapping("/answer/submit")
    public BaseResponse<SubmitAnswerResult> submitAnswer(@RequestBody SubmitAnswerRequest req,
                                                         HttpServletRequest request) {
        Long userId = userId(request);
        ThrowUtils.throwIf(req.questionId() == null, ErrorCode.PARAMS_ERROR, "questionId 必填");
        ThrowUtils.throwIf(req.answer() == null || req.answer().isBlank(), ErrorCode.PARAMS_ERROR, "答案不能为空");
        ThrowUtils.throwIf(req.answer().length() > 20000, ErrorCode.PARAMS_ERROR, "答案过长（上限 2 万字）");
        Question question = questionMapper.selectById(req.questionId());
        ThrowUtils.throwIf(question == null, ErrorCode.NOT_FOUND_ERROR, "题目不存在");

        // 1. LLM 客观评分（廉价模型）
        AnswerScoreService.ScoreResult score = scoreService.score(question, req.answer());
        int rating = AnswerScoreService.mapRating(score.score());

        // 2. FSRS 更新 + 不可变流水
        String attemptId = UUID.randomUUID().toString();
        int duration = req.durationSeconds() == null ? 0 : req.durationSeconds();
        ReviewOutcome outcome = cardService.recordAnswerReview(userId, req.questionId(), rating,
                duration, req.answer(), score.feedback(), attemptId);

        // 3. 异步记忆抽取（ADD-only ES 管线，失败不阻断）
        cardService.sendExtractEvent(attemptId, userId, question, req.answer());

        log.info("答案提交: userId={}, questionId={}, score={}, rating={}, 下次复习={}",
                userId, req.questionId(), score.score(), rating, outcome.nextReviewAt());
        return ResultUtils.success(new SubmitAnswerResult(attemptId, score.score(), rating,
                score.feedback(), score.hitPoints(), score.missingPoints(),
                outcome.intervalDays(), outcome.nextReviewAt(), outcome.stability()));
    }

    // ==================== 复习与可视化 ====================

    /** 今日到期复习列表（逾期优先） */
    @GetMapping("/review/today")
    public BaseResponse<List<TodayReviewItem>> todayReview(HttpServletRequest request) {
        Long userId = userId(request);
        List<UserMemoryCard> cards = cardService.dueCards(userId, 100);
        if (cards.isEmpty()) {
            return ResultUtils.success(List.of());
        }
        List<Long> questionIds = cards.stream().map(UserMemoryCard::getQuestionId).toList();
        Map<Long, Question> questionMap = questionMapper.selectBatchIds(questionIds).stream()
                .collect(Collectors.toMap(Question::getId, Function.identity(), (a, b) -> a));
        LocalDateTime now = LocalDateTime.now();
        List<TodayReviewItem> items = new ArrayList<>();
        for (UserMemoryCard card : cards) {
            Question q = questionMap.get(card.getQuestionId());
            items.add(new TodayReviewItem(card.getQuestionId(),
                    q == null ? "题目已删除" : q.getTitle(),
                    card.getTopicTag(), card.getNextReviewAt(), card.getState(),
                    card.getReps(), card.getLapses(), card.getStability(),
                    card.getNextReviewAt().isBefore(now.minusDays(1))));
        }
        return ResultUtils.success(items);
    }

    /** 单题记忆卡详情 + 未来 30 天遗忘曲线 + 最近 10 次复习流水 */
    @GetMapping("/card/{questionId}")
    public BaseResponse<Map<String, Object>> cardDetail(@PathVariable Long questionId,
                                                        HttpServletRequest request) {
        return ResultUtils.success(cardService.cardDetail(userId(request), questionId));
    }

    /** 今日统计：复习数 / 连续天数 / 累计时长 / 近 7 日趋势 */
    @GetMapping("/stats")
    public BaseResponse<Map<String, Object>> stats(HttpServletRequest request) {
        return ResultUtils.success(cardService.stats(userId(request)));
    }

    /** GitHub 式复习热力图（默认近 365 天） */
    @GetMapping("/heatmap")
    public BaseResponse<List<Map<String, Object>>> heatmap(
            @RequestParam(defaultValue = "365") int days, HttpServletRequest request) {
        return ResultUtils.success(cardService.heatmap(userId(request), days));
    }

    // ==================== 每日提醒 ====================

    /** 配置每日复习时间（HH:mm） */
    @PostMapping("/schedule/config")
    public BaseResponse<Boolean> scheduleConfig(@RequestBody ScheduleConfigRequest req,
                                                HttpServletRequest request) {
        ThrowUtils.throwIf(req.dailyTime() == null || !req.dailyTime().matches("^\\d{2}:\\d{2}$"),
                ErrorCode.PARAMS_ERROR, "dailyTime 格式应为 HH:mm");
        reminderScheduler.configure(userId(request), req.dailyTime());
        return ResultUtils.success(true);
    }

    /** 站内红点：是否有待复习提醒 */
    @GetMapping("/reminder")
    public BaseResponse<Map<String, Object>> reminder(HttpServletRequest request) {
        Long userId = userId(request);
        boolean pending = Boolean.TRUE.equals(redis.hasKey(
                ReviewReminderScheduler.REMINDER_KEY.formatted(userId)));
        long dueCount = cardService.dueCards(userId, 200).size();
        return ResultUtils.success(Map.of("pending", pending, "dueCount", dueCount));
    }

    /** 用户进入复习页后清除红点 */
    @PostMapping("/reminder/ack")
    public BaseResponse<Boolean> ackReminder(HttpServletRequest request) {
        redis.delete(ReviewReminderScheduler.REMINDER_KEY.formatted(userId(request)));
        return ResultUtils.success(true);
    }

    // ==================== 复习 Agent 连续会话（里程碑 B） ====================

    /** 启动今日复习 Agent 会话（逾期优先 + 变式提问） */
    @PostMapping("/review/session/start")
    public BaseResponse<ReviewSessionStartVO> startReviewSession(
            @RequestBody(required = false) ReviewSessionStartRequest req,
            HttpServletRequest request) {
        Integer limit = req != null ? req.limit() : 10;
        return ResultUtils.success(reviewSessionService.startSession(userId(request), limit));
    }

    /** 提交当前复习题回答 -> AI 评分 + FSRS 更新 -> 自动推送下一题 */
    @PostMapping("/review/session/answer")
    public BaseResponse<ReviewSessionAnswerVO> answerReviewSession(
            @RequestBody ReviewSessionAnswerRequest req,
            HttpServletRequest request) {
        ThrowUtils.throwIf(req.sessionId() == null || req.sessionId().isBlank(),
                ErrorCode.PARAMS_ERROR, "sessionId 必填");
        ThrowUtils.throwIf(req.answer() == null || req.answer().isBlank(),
                ErrorCode.PARAMS_ERROR, "回答不能为空");
        return ResultUtils.success(reviewSessionService.submitAnswer(
                userId(request), req.sessionId(), req.answer(), req.durationSeconds()));
    }

    /** 查询复习会话进度 */
    @GetMapping("/review/session/{sessionId}")
    public BaseResponse<ReviewSessionStartVO> getReviewSession(
            @PathVariable String sessionId, HttpServletRequest request) {
        return ResultUtils.success(reviewSessionService.getSession(userId(request), sessionId));
    }

    private Long userId(HttpServletRequest request) {
        return (Long) request.getAttribute("userId");
    }
}
