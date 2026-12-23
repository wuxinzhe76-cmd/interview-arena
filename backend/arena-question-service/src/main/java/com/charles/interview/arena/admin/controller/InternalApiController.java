package com.charles.interview.arena.admin.controller;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.charles.interview.arena.admin.service.QuestionService;
import com.charles.interview.arena.agent.rag.service.HybridRetriever;
import com.charles.interview.arena.agent.rag.service.RerankService;
import com.charles.interview.arena.common.BaseResponse;
import com.charles.interview.arena.common.ErrorCode;
import com.charles.interview.arena.common.ResultUtils;
import com.charles.interview.arena.exception.BusinessException;
import com.charles.interview.arena.mapper.QuestionBankQuestionMapper;
import com.charles.interview.arena.mapper.QuestionMapper;
import com.charles.interview.arena.mapper.UserMemoryCardMapper;
import com.charles.interview.arena.mapper.UserQuestionMasteryMapper;
import com.charles.interview.arena.model.dto.internal.MasteryItem;
import com.charles.interview.arena.model.dto.internal.OverdueQuestionItem;
import com.charles.interview.arena.model.dto.internal.QuestionPickRequest;
import com.charles.interview.arena.model.dto.internal.RetrievalItem;
import com.charles.interview.arena.model.dto.internal.RetrievalRequest;
import com.charles.interview.arena.model.entity.Question;
import com.charles.interview.arena.model.entity.QuestionBankQuestion;
import com.charles.interview.arena.model.entity.UserMemoryCard;
import com.charles.interview.arena.model.entity.UserQuestionMastery;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 服务间内部接口（/api/internal/**）
 * <p>
 * 调用方：arena-interview-service（Feign）、Python arena-job-service（httpx）。
 * 鉴权：不走用户 JWT（JwtInterceptor 白名单放行），
 * 由本控制器统一校验 X-Internal-Token 共享密钥。
 * <p>
 * 抽题/检索逻辑从面试服务工具层下沉到这里，
 * 保证「题目数据访问只发生在题库服务」的微服务边界。
 */
@Slf4j
@RestController
@RequestMapping("/api/internal")
@RequiredArgsConstructor
public class InternalApiController {

    private final QuestionService questionService;
    private final QuestionBankQuestionMapper questionBankQuestionMapper;
    private final QuestionMapper questionMapper;
    private final UserQuestionMasteryMapper masteryMapper;
    private final UserMemoryCardMapper memoryCardMapper;
    private final HybridRetriever hybridRetriever;
    private final RerankService rerankService;

    @Value("${INTERNAL_TOKEN:arena-internal-2026}")
    private String internalToken;

    private void checkToken(String token) {
        if (token == null || !token.equals(internalToken)) {
            throw new BusinessException(ErrorCode.FORBIDDEN_ERROR.getCode(), "内部接口密钥无效");
        }
    }

    /** 题目详情（含参考答案） */
    @GetMapping("/question/{id}")
    public BaseResponse<Question> getQuestion(@PathVariable("id") Long id,
                                              @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        checkToken(token);
        return ResultUtils.success(questionService.getById(id));
    }

    /**
     * 抽题：topic 优先（记忆驱动薄弱点出题）→ 指定题库 → 全库随机。
     * 原 PickQuestionTool 中的 SQL 逻辑下沉至此。
     */
    @PostMapping("/question/pick")
    public BaseResponse<Question> pickQuestion(@RequestBody QuestionPickRequest request,
                                               @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        checkToken(token);
        List<Long> excludeIds = request.excludeIds() != null ? request.excludeIds() : Collections.emptyList();

        // 1. topic 优先：按薄弱点主题模糊匹配
        if (request.topic() != null && !request.topic().isBlank()) {
            LambdaQueryWrapper<Question> wrapper = new LambdaQueryWrapper<Question>()
                    .like(Question::getTitle, request.topic())
                    .last("ORDER BY RAND() LIMIT 1");
            Question q = questionService.getOne(wrapper);
            if (q != null) {
                return ResultUtils.success(q);
            }
        }

        // 2. 指定题库模式
        if (request.mode() != null && request.mode() == 1 && request.bankId() != null) {
            LambdaQueryWrapper<QuestionBankQuestion> wrapper = new LambdaQueryWrapper<QuestionBankQuestion>()
                    .eq(QuestionBankQuestion::getQuestionBankId, request.bankId());
            if (!excludeIds.isEmpty()) {
                wrapper.notIn(QuestionBankQuestion::getQuestionId, excludeIds);
            }
            wrapper.last("ORDER BY RAND() LIMIT 1");
            QuestionBankQuestion rel = questionBankQuestionMapper.selectOne(wrapper);
            return ResultUtils.success(rel != null ? questionService.getById(rel.getQuestionId()) : null);
        }

        // 3. 全库随机
        LambdaQueryWrapper<Question> wrapper = new LambdaQueryWrapper<>();
        if (!excludeIds.isEmpty()) {
            wrapper.notIn(Question::getId, excludeIds);
        }
        wrapper.last("ORDER BY RAND() LIMIT 1");
        return ResultUtils.success(questionService.getOne(wrapper));
    }

    /** 题目列表（关键词可选） */
    @GetMapping("/question/list")
    public BaseResponse<List<Question>> listQuestions(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "limit", defaultValue = "10") Integer limit,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        checkToken(token);
        int queryLimit = Math.min(limit != null ? limit : 10, 100);
        LambdaQueryWrapper<Question> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            wrapper.like(Question::getTitle, keyword);
        }
        wrapper.last("LIMIT " + queryLimit);
        return ResultUtils.success(questionService.list(wrapper));
    }

    /** 混合检索 + Cross-Encoder 精排（向量 + BM25 → RRF → Top-K） */
    @PostMapping("/retrieval/hybrid")
    public BaseResponse<List<RetrievalItem>> hybridRetrieve(
            @RequestBody RetrievalRequest request,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        checkToken(token);
        if (request.query() == null || request.query().isBlank()) {
            return ResultUtils.success(Collections.emptyList());
        }
        int topK = request.topK() != null ? request.topK() : 5;
        List<Document> candidates = hybridRetriever.retrieve(request.query());
        List<Document> topDocs = rerankService.rerank(request.query(), candidates, topK);

        List<RetrievalItem> items = new ArrayList<>();
        for (Document doc : topDocs) {
            Map<String, Object> meta = doc.getMetadata();
            Long questionId = meta.get("questionId") != null
                    ? Long.parseLong(String.valueOf(meta.get("questionId"))) : null;
            String title = String.valueOf(meta.getOrDefault("title", ""));
            Double score = meta.get("score") != null
                    ? Double.parseDouble(String.valueOf(meta.get("score"))) : null;
            items.add(new RetrievalItem(questionId, title, doc.getText(), null, null, score));
        }
        log.info("内部混合检索: query='{}', 命中 {} 条", request.query(), items.size());
        return ResultUtils.success(items);
    }

    /** 用户题目掌握度（DeepTutor Gap 分析数据源） */
    @GetMapping("/mastery/{userId}")
    public BaseResponse<List<MasteryItem>> mastery(
            @PathVariable("userId") Long userId,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        checkToken(token);
        List<UserQuestionMastery> rows = masteryMapper.selectList(
                new LambdaQueryWrapper<UserQuestionMastery>().eq(UserQuestionMastery::getUserId, userId));
        if (rows.isEmpty()) {
            return ResultUtils.success(Collections.emptyList());
        }
        List<Long> qids = rows.stream().map(UserQuestionMastery::getQuestionId).toList();
        Map<Long, Question> questions = questionMapper.selectBatchIds(qids).stream()
                .collect(Collectors.toMap(Question::getId, Function.identity()));

        List<MasteryItem> items = rows.stream().map(row -> {
            Question q = questions.get(row.getQuestionId());
            double score = switch (row.getStatus() == null ? "" : row.getStatus()) {
                case "mastered" -> 1.0;
                case "learning" -> 0.5;
                case "weak" -> 0.2;
                default -> 0.3;
            };
            return new MasteryItem(row.getQuestionId(),
                    q != null ? q.getTitle() : "",
                    q != null ? q.getTags() : Collections.emptyList(),
                    score, row.getReviewCount());
        }).toList();
        return ResultUtils.success(items);
    }

    /** 用户 FSRS 到期/逾期未复习题列表（供面试模式 4 查漏优先出题） */
    @GetMapping("/memory/overdue/{userId}")
    public BaseResponse<List<OverdueQuestionItem>> overdueQuestions(
            @PathVariable("userId") Long userId,
            @RequestParam(value = "limit", defaultValue = "20") Integer limit,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        checkToken(token);
        int queryLimit = Math.min(limit != null ? limit : 20, 50);
        List<UserMemoryCard> cards = memoryCardMapper.selectList(
                new LambdaQueryWrapper<UserMemoryCard>()
                        .eq(UserMemoryCard::getUserId, userId)
                        .le(UserMemoryCard::getNextReviewAt, LocalDateTime.now())
                        .orderByAsc(UserMemoryCard::getNextReviewAt)
                        .last("LIMIT " + queryLimit));
        if (cards.isEmpty()) {
            return ResultUtils.success(Collections.emptyList());
        }
        List<Long> qids = cards.stream().map(UserMemoryCard::getQuestionId).toList();
        Map<Long, Question> qMap = questionMapper.selectBatchIds(qids).stream()
                .collect(Collectors.toMap(Question::getId, Function.identity()));
        List<OverdueQuestionItem> items = cards.stream()
                .map(c -> {
                    Question q = qMap.get(c.getQuestionId());
                    return new OverdueQuestionItem(
                            c.getQuestionId(),
                            q != null ? q.getTitle() : "",
                            c.getState(),
                            c.getStability(),
                            c.getLapses(),
                            c.getNextReviewAt());
                })
                .toList();
        return ResultUtils.success(items);
    }
}
