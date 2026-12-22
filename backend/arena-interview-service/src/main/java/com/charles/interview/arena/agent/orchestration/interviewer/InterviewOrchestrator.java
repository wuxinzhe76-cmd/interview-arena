package com.charles.interview.arena.agent.orchestration.interviewer;

import java.time.Duration;
import java.util.Collections;
import java.util.List;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.charles.interview.arena.agent.guardrail.input.InputSanitizer;
import com.charles.interview.arena.agent.guardrail.output.OutputMonitor;
import com.charles.interview.arena.agent.harness.common.TokenBudget;
import com.charles.interview.arena.agent.llm.prompt.PromptManager;
import com.charles.interview.arena.agent.memory.MemoryFacade;
import com.charles.interview.arena.agent.orchestration.harness.ThreeLayerController;
import com.charles.interview.arena.agent.orchestration.interviewer.strategy.InterviewContext;
import com.charles.interview.arena.agent.orchestration.interviewer.strategy.InterviewContextStrategy;
import com.charles.interview.arena.agent.orchestration.react.ReActExecutor;
import com.charles.interview.arena.agent.orchestration.react.ReActRequest;
import com.charles.interview.arena.agent.orchestration.react.ReActResult;
import com.charles.interview.arena.agent.planning.PlanningService;
import com.charles.interview.arena.agent.planning.harness.GoalDriftDetector;
import com.charles.interview.arena.agent.planning.harness.LoopDetector;
import com.charles.interview.arena.agent.planning.model.PlanningDecision;
import com.charles.interview.arena.agent.runtime.state.AgentStateStore;
import com.charles.interview.arena.agent.runtime.state.InterviewAgentState;
import com.charles.interview.arena.agent.tool.api.ToolExecutor;
import com.charles.interview.arena.agent.tool.api.ToolInput;
import com.charles.interview.arena.agent.tool.api.ToolResult;
import com.charles.interview.arena.common.ErrorCode;
import com.charles.interview.arena.exception.ThrowUtils;
import com.charles.interview.arena.mapper.InterviewReportMapper;
import com.charles.interview.arena.mapper.InterviewSessionMapper;
import com.charles.interview.arena.model.dto.interview.AiInterviewResponseDTO;
import com.charles.interview.arena.model.dto.interview.InterviewAnswerDTO;
import com.charles.interview.arena.model.dto.interview.InterviewStartDTO;
import com.charles.interview.arena.model.entity.InterviewReport;
import com.charles.interview.arena.model.entity.InterviewSession;
import com.charles.interview.arena.model.entity.Question;
import com.charles.interview.arena.model.enums.ActionDirectiveEnum;
import com.charles.interview.arena.model.enums.InterviewModeEnum;
import com.charles.interview.arena.model.vo.InterviewAnswerVO;
import com.charles.interview.arena.model.vo.InterviewReportVO;
import com.charles.interview.arena.model.vo.InterviewSessionVO;
import com.charles.interview.arena.model.vo.InterviewStartVO;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 面试编排器（Orchestrator）-- 状态机护栏 + 双模式策略 + 分布式锁 + ReAct 决策
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InterviewOrchestrator {

    private final ToolExecutor toolExecutor;
    private final MemoryFacade memoryFacade;
    private final AgentStateStore agentStateStore;
    private final PlanningService planningService;
    private final ThreeLayerController threeLayerController;
    private final InterviewSessionMapper sessionMapper;
    private final InterviewReportMapper reportMapper;
    private final ReActExecutor reActExecutor;
    private final InterviewLlmService interviewLlmService;
    private final PromptManager promptManager;
    private final KafkaReportProducer kafkaReportProducer;
    private final ObjectMapper objectMapper;
    private final DistributedSessionLock distributedSessionLock;
    private final List<InterviewContextStrategy> contextStrategies;
    private final StringRedisTemplate stringRedisTemplate;

    // Harness 组件
    private final InputSanitizer inputSanitizer;
    private final OutputMonitor outputMonitor;
    private final LoopDetector loopDetector;
    private final GoalDriftDetector goalDriftDetector;
    private final TokenBudget tokenBudget;

    private static final String STRATEGY_CTX_PREFIX = "interview:strategy:ctx:";
    private static final Duration STRATEGY_CTX_TTL = Duration.ofHours(2);

    private static final List<String> INTERVIEWER_TOOLS =
            List.of("getQuestionDetail", "pickQuestion", "getWeakPoints");

    // ==================== 1. 开始面试 ====================

    public InterviewStartVO startInterview(InterviewStartDTO dto, Long userId) {
        InterviewModeEnum modeEnum = InterviewModeEnum.fromValue(dto.getMode());
        ThrowUtils.throwIf(modeEnum == null, ErrorCode.PARAMS_ERROR, "不支持的面试模式: " + dto.getMode());

        // 1. 解析双模式策略上下文（mode=3 JD+简历压测 / mode=4 简历+FSRS查漏）
        InterviewContext ctx = resolveStrategyContext(dto.getMode(), userId, dto.getBankId());

        // 2. 创建面试会话
        InterviewSession session = new InterviewSession();
        session.setUserId(userId);
        session.setMode(dto.getMode());
        session.setBankId(dto.getBankId());
        session.setStatus(0);
        sessionMapper.insert(session);
        Long sessionId = session.getId();

        // 保存策略上下文到 Redis，供后续每轮 ReAct 注入 Prompt
        if (ctx.contextPrompt() != null && !ctx.contextPrompt().isBlank()) {
            saveStrategyContext(sessionId, ctx.contextPrompt());
        }

        // 3. 抽第一道题（优先按策略给出的 FSRS 逾期题 / JD Gap 主题出题）
        ToolResult pickResult = toolExecutor.execute("pickQuestion",
                ToolInput.builder().sessionId(sessionId).userId(userId).build()
                        .with("mode", dto.getMode())
                        .with("bankId", dto.getBankId())
                        .with("isFirst", true)
                        .with("priorityQuestionIds", ctx.priorityQuestionIds())
                        .with("priorityTopics", ctx.priorityTopics()));
        Question firstQuestion = pickResult.getDataAs(Question.class);
        ThrowUtils.throwIf(firstQuestion == null, ErrorCode.OPERATION_ERROR, "题库中暂无可用题目");

        // 4. 生成开场提问
        AiInterviewResponseDTO aiResp = interviewLlmService.generateOpening(firstQuestion);
        String openingQuestion = aiResp.getReplyToUser();

        // 5. 记住这一轮
        memoryFacade.rememberTurn(sessionId, firstQuestion.getId(), "assistant", openingQuestion, 0);

        log.info("面试开始: sessionId={}, userId={}, mode={}, questionId={}",
                sessionId, userId, dto.getMode(), firstQuestion.getId());

        InterviewStartVO vo = new InterviewStartVO();
        vo.setSessionId(sessionId);
        vo.setOpeningQuestion(openingQuestion);
        vo.setStrategySummary(ctx.summary());
        vo.setFocusTopics(ctx.priorityTopics());
        return vo;
    }

    // ==================== 2. 提交回答 ====================

    public InterviewAnswerVO answerInterview(InterviewAnswerDTO dto, Long userId) {
        Long sessionId = dto.getSessionId();
        DistributedSessionLock.LockHandle handle = distributedSessionLock.tryLock(sessionId, 3000);
        ThrowUtils.throwIf(handle == null, ErrorCode.OPERATION_ERROR, "上一条回答正在处理中，请勿重复提交");
        try {
            InterviewSession session = sessionMapper.selectById(sessionId);
            ThrowUtils.throwIf(session == null, ErrorCode.NOT_FOUND_ERROR, "面试会话不存在");
            ThrowUtils.throwIf(session.getStatus() != 0, ErrorCode.OPERATION_ERROR, "面试已结束，不能继续作答");
            ThrowUtils.throwIf(!userId.equals(session.getUserId()), ErrorCode.NO_AUTH_ERROR, "无权操作该面试会话");
            return doAnswerInterview(dto, userId, session);
        } finally {
            distributedSessionLock.unlock(handle);
        }
    }

    private InterviewAnswerVO doAnswerInterview(InterviewAnswerDTO dto, Long userId, InterviewSession session) {
        Long sessionId = dto.getSessionId();

        // 0. Harness：防注入清洗
        String sanitizedAnswer = inputSanitizer.sanitizeInput(dto.getAnswer());

        // 0.5 Harness：目标漂移检测
        String driftResponse = goalDriftDetector.checkDrift(sessionId, sanitizedAnswer);
        if (driftResponse != null) {
            return handleDrift(sessionId, session, sanitizedAnswer, driftResponse);
        }

        // 1. 记住用户回答
        Long currentQuestionId = agentStateStore.getCurrentQuestion(sessionId);
        memoryFacade.rememberTurn(sessionId, currentQuestionId, "user", sanitizedAnswer,
                (int) agentStateStore.getRound(sessionId) + 1);

        // 2. 推进轮次
        long newRound = agentStateStore.incrementRound(sessionId);
        long newQuestionRound = agentStateStore.incrementQuestionRound(sessionId);

        // 3. Harness：循环检测
        if (loopDetector.detectLoop(sessionId, sanitizedAnswer)) {
            log.warn("检测到对话循环，强制切换下一题: sessionId={}", sessionId);
            return handleNextQuestion(sessionId, session, newRound);
        }

        // 4. 取当前题目
        ToolResult questionResult = toolExecutor.execute("getQuestionDetail",
                ToolInput.builder().sessionId(sessionId).build()
                        .with("questionId", currentQuestionId));
        Question currentQuestion = questionResult.getDataAs(Question.class);

        // 4.5 加载状态 + 可用动作
        InterviewAgentState state = agentStateStore.load(sessionId);
        String actionsPrompt = planningService.renderActionsForPrompt(state);

        // 5. ReAct 决策循环（注入双模式策略上下文）
        ReActResult reactResult = reActExecutor.run(ReActRequest.builder()
                .sessionId(sessionId)
                .userId(userId)
                .persona(promptManager.get("interviewer-react-persona"))
                .task(buildInterviewTask(currentQuestion, currentQuestionId,
                        newQuestionRound, newRound, sanitizedAnswer, sessionId, actionsPrompt))
                .finalAnswerSpec(promptManager.get("interview-final-answer-spec"))
                .allowedTools(INTERVIEWER_TOOLS)
                .build());

        AiInterviewResponseDTO aiResp = parseFinalAnswer(reactResult);

        // 6. Harness：答案泄露检测 + 输出监控
        if (currentQuestion != null
                && interviewLlmService.isAnswerLeaked(aiResp.getReplyToUser(), currentQuestion.getAnswer())) {
            aiResp = interviewLlmService.safeResponse();
        }
        aiResp.setReplyToUser(outputMonitor.monitor(aiResp.getReplyToUser()));

        // 7. 状态对齐
        boolean modelPickedNext = reactResult.isSuccess() && reactResult.calledTool("pickQuestion");
        String directiveValue = aiResp.getActionDirective();
        if (modelPickedNext && ActionDirectiveEnum.fromValue(directiveValue) == ActionDirectiveEnum.DEEP_DIVE) {
            directiveValue = ActionDirectiveEnum.NEXT_QUESTION.getValue();
        }

        // 8. PlanningService + ThreeLayerController 双重硬约束
        PlanningDecision decision = planningService.validateActionString(directiveValue, state);

        // 9. 记住 AI 回复
        memoryFacade.rememberTurn(sessionId, currentQuestionId, "assistant",
                aiResp.getReplyToUser(), (int) newRound);

        // 10. 指令路由
        boolean ended = false;
        switch (decision.action()) {
            case DEEP_DIVE -> log.info("面试 {} 继续追问: questionRound={}, source={}",
                    sessionId, newQuestionRound, decision.source());
            case PROPOSE_NEXT_QUESTION -> {
                if (!modelPickedNext) {
                    InterviewAnswerVO nextVo = handleNextQuestion(sessionId, session, newRound);
                    nextVo.setCurrentTopicMastery(aiResp.getCurrentTopicMastery());
                    return nextVo;
                }
            }
            case END_INTERVIEW -> ended = true;
            default -> { }
        }

        if (ended) {
            doEndInterview(session, sessionId, userId);
        }

        String voDirective = switch (decision.action()) {
            case PROPOSE_NEXT_QUESTION -> ActionDirectiveEnum.NEXT_QUESTION.getValue();
            case END_INTERVIEW -> ActionDirectiveEnum.END_INTERVIEW.getValue();
            default -> ActionDirectiveEnum.DEEP_DIVE.getValue();
        };

        InterviewAnswerVO vo = new InterviewAnswerVO();
        vo.setReplyToUser(aiResp.getReplyToUser());
        vo.setActionDirective(voDirective);
        vo.setCurrentTopicMastery(aiResp.getCurrentTopicMastery());
        vo.setIsEnded(ended);
        return vo;
    }

    // ==================== 3. 结束面试 ====================

    public Boolean endInterview(Long sessionId, Long userId) {
        DistributedSessionLock.LockHandle handle = distributedSessionLock.tryLock(sessionId, 5000);
        ThrowUtils.throwIf(handle == null, ErrorCode.OPERATION_ERROR, "会话繁忙，请稍后再试");
        try {
            InterviewSession session = sessionMapper.selectById(sessionId);
            if (session == null || session.getStatus() != 0) {
                return true;
            }
            ThrowUtils.throwIf(!userId.equals(session.getUserId()), ErrorCode.NO_AUTH_ERROR, "无权操作该面试会话");
            doEndInterview(session, sessionId, userId);
            return true;
        } finally {
            distributedSessionLock.unlock(handle);
        }
    }

    // ==================== 4. 报告查询与历史记录 ====================

    public InterviewReportVO getReport(Long sessionId, Long userId) {
        InterviewSession session = sessionMapper.selectById(sessionId);
        ThrowUtils.throwIf(session == null, ErrorCode.NOT_FOUND_ERROR, "面试会话不存在");
        ThrowUtils.throwIf(!userId.equals(session.getUserId()), ErrorCode.NO_AUTH_ERROR, "无权查看该面试报告");

        InterviewReportVO vo = new InterviewReportVO();
        vo.setSessionId(sessionId);
        vo.setMode(session.getMode());
        vo.setStatus(session.getStatus());

        InterviewReport report = reportMapper.selectOne(
                new LambdaQueryWrapper<InterviewReport>().eq(InterviewReport::getSessionId, sessionId));
        if (report == null) {
            vo.setOverallScore(session.getScore());
            vo.setStrengths(Collections.emptyList());
            vo.setWeaknesses(Collections.emptyList());
            vo.setSuggestions(Collections.emptyList());
            vo.setLearningPath(Collections.emptyList());
            return vo;
        }

        vo.setStatus(2);
        vo.setOverallScore(report.getOverallScore());
        vo.setSummary(report.getSummary());
        vo.setStrengths(parseJsonList(report.getStrengthsJson()));
        vo.setWeaknesses(parseJsonList(report.getWeaknessesJson()));
        vo.setSuggestions(parseJsonList(report.getSuggestionsJson()));
        vo.setLearningPath(parseJsonList(report.getLearningPathJson()));
        vo.setMarkdownContent(report.getMarkdownContent());
        vo.setCreateTime(report.getCreateTime());
        return vo;
    }

    public List<InterviewSessionVO> listHistory(Long userId) {
        List<InterviewSession> sessions = sessionMapper.selectList(
                new LambdaQueryWrapper<InterviewSession>()
                        .eq(InterviewSession::getUserId, userId)
                        .orderByDesc(InterviewSession::getCreateTime)
                        .last("LIMIT 20"));
        return sessions.stream().map(s -> {
            InterviewSessionVO vo = new InterviewSessionVO();
            vo.setSessionId(s.getId());
            vo.setMode(s.getMode());
            InterviewModeEnum m = InterviewModeEnum.fromValue(s.getMode());
            vo.setModeName(m != null ? m.getMessage() : "模拟面试");
            vo.setBankId(s.getBankId());
            vo.setStatus(s.getStatus());
            vo.setScore(s.getScore());
            vo.setCreateTime(s.getCreateTime());
            return vo;
        }).toList();
    }

    // ==================== 内部方法 ====================

    private InterviewContext resolveStrategyContext(Integer mode, Long userId, Long bankId) {
        if (contextStrategies != null) {
            for (InterviewContextStrategy strategy : contextStrategies) {
                if (strategy.supportedMode() == mode) {
                    return strategy.buildContext(userId, bankId);
                }
            }
        }
        InterviewModeEnum m = InterviewModeEnum.fromValue(mode);
        return InterviewContext.empty(mode, m != null ? m.getMessage() : "模拟面试");
    }

    private void saveStrategyContext(Long sessionId, String contextPrompt) {
        try {
            stringRedisTemplate.opsForValue().set(STRATEGY_CTX_PREFIX + sessionId, contextPrompt, STRATEGY_CTX_TTL);
        } catch (Exception e) {
            log.debug("缓存策略上下文失败（忽略）: sessionId={}, err={}", sessionId, e.getMessage());
        }
    }

    private String loadStrategyContext(Long sessionId) {
        try {
            return stringRedisTemplate.opsForValue().get(STRATEGY_CTX_PREFIX + sessionId);
        } catch (Exception e) {
            return null;
        }
    }

    private InterviewAnswerVO handleDrift(Long sessionId, InterviewSession session,
                                          String sanitizedAnswer, String driftResponse) {
        long currentRound = agentStateStore.getRound(sessionId);
        Long questionId = agentStateStore.getCurrentQuestion(sessionId);
        memoryFacade.saveRecordOnly(sessionId, questionId, "user", sanitizedAnswer, (int) currentRound + 1);
        memoryFacade.saveRecordOnly(sessionId, questionId, "assistant", driftResponse, (int) currentRound + 1);

        if (goalDriftDetector.shouldForceNextQuestion(sessionId)) {
            return handleNextQuestion(sessionId, session, currentRound + 1);
        }

        InterviewAnswerVO vo = new InterviewAnswerVO();
        vo.setReplyToUser(driftResponse);
        vo.setActionDirective(ActionDirectiveEnum.DEEP_DIVE.getValue());
        vo.setCurrentTopicMastery(0);
        vo.setIsEnded(false);
        return vo;
    }

    private InterviewAnswerVO handleNextQuestion(Long sessionId, InterviewSession session, long currentRound) {
        ToolResult pickResult = toolExecutor.execute("pickQuestion",
                ToolInput.builder().sessionId(sessionId).userId(session.getUserId()).build()
                        .with("mode", session.getMode())
                        .with("bankId", session.getBankId())
                        .with("excludeUsed", true));

        if (!pickResult.isSuccess() || pickResult.getData() == null) {
            doEndInterview(session, sessionId, session.getUserId());
            InterviewAnswerVO vo = new InterviewAnswerVO();
            vo.setReplyToUser("题库已全部讨论完毕，本次面试到此结束。");
            vo.setActionDirective(ActionDirectiveEnum.END_INTERVIEW.getValue());
            vo.setIsEnded(true);
            return vo;
        }

        Question nextQuestion = pickResult.getDataAs(Question.class);
        AiInterviewResponseDTO transResp = interviewLlmService.generateTransition(nextQuestion);
        String replyToUser = transResp.getReplyToUser();

        memoryFacade.rememberTurn(sessionId, nextQuestion.getId(), "assistant", replyToUser, (int) currentRound);

        InterviewAnswerVO vo = new InterviewAnswerVO();
        vo.setReplyToUser(replyToUser);
        vo.setActionDirective(ActionDirectiveEnum.NEXT_QUESTION.getValue());
        vo.setCurrentTopicMastery(0);
        vo.setIsEnded(false);
        return vo;
    }

    private void doEndInterview(InterviewSession session, Long sessionId, Long userId) {
        session.setStatus(1);
        sessionMapper.updateById(session);

        kafkaReportProducer.sendInterviewReportEvent(sessionId, userId);

        goalDriftDetector.clear(sessionId);
        loopDetector.clear(sessionId);
        tokenBudget.clearSession(sessionId.toString());
        memoryFacade.clearAll(sessionId);
        agentStateStore.clear(sessionId);
        distributedSessionLock.cleanupLocal(sessionId);
        try {
            stringRedisTemplate.delete(STRATEGY_CTX_PREFIX + sessionId);
        } catch (Exception ignored) { }

        log.info("面试结束: sessionId={}, userId={}", sessionId, userId);
    }

    private String buildInterviewTask(Question currentQuestion, Long currentQuestionId,
                                      long questionRound, long totalRound,
                                      String userAnswer, Long sessionId, String actionsPrompt) {
        String title = currentQuestion != null && currentQuestion.getTitle() != null
                ? currentQuestion.getTitle() : "（未知）";
        List<String> history = memoryFacade.getRecentHistory(sessionId);
        String historyText = history.isEmpty() ? "（暂无历史对话）" : String.join("\n", history);
        String strategyCtx = loadStrategyContext(sessionId);

        StringBuilder sb = new StringBuilder();
        if (strategyCtx != null && !strategyCtx.isBlank()) {
            sb.append(strategyCtx).append("\n\n");
        }
        sb.append("当前题目：ID=").append(currentQuestionId).append("，标题：").append(title).append("\n")
                .append("本题已追问轮次：").append(questionRound).append("；面试总轮次：").append(totalRound).append("\n\n")
                .append("【可用动作】\n").append(actionsPrompt).append("\n\n")
                .append("【最近对话】\n").append(historyText).append("\n\n")
                .append("【候选人本轮回答】\n").append(userAnswer).append("\n\n")
                .append("请先调用 getQuestionDetail 获取本题参考答案并评估候选人回答，")
                .append("然后从可用动作中选择一个,最后输出 final_answer。");
        return sb.toString();
    }

    private AiInterviewResponseDTO parseFinalAnswer(ReActResult reactResult) {
        if (!reactResult.isSuccess()) {
            log.warn("ReAct 循环失败，降级为兜底响应: {}", reactResult.getErrorMessage());
            return interviewLlmService.fallbackResponse();
        }
        try {
            AiInterviewResponseDTO dto = objectMapper.convertValue(
                    reactResult.getFinalAnswer(), AiInterviewResponseDTO.class);
            if (dto == null || dto.getReplyToUser() == null || dto.getReplyToUser().isBlank()) {
                return interviewLlmService.fallbackResponse();
            }
            if (dto.getCurrentTopicMastery() == null) {
                dto.setCurrentTopicMastery(0);
            }
            return dto;
        } catch (Exception e) {
            log.warn("final_answer 解析失败，降级为兜底响应: {}", e.getMessage());
            return interviewLlmService.fallbackResponse();
        }
    }

    private List<String> parseJsonList(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }
}
