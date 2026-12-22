package com.charles.interview.arena.agent.client;

import java.util.List;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import com.charles.interview.arena.common.BaseResponse;
import com.charles.interview.arena.model.dto.internal.OverdueQuestionItem;
import com.charles.interview.arena.model.dto.internal.QuestionPickRequest;
import com.charles.interview.arena.model.dto.internal.RetrievalItem;
import com.charles.interview.arena.model.dto.internal.RetrievalRequest;
import com.charles.interview.arena.model.entity.Question;

/**
 * 题库服务内部接口客户端（服务间唯一同步契约）
 * <p>
 * 走 Nacos 服务发现负载均衡；X-Internal-Token 由 FeignInternalConfig 统一注入。
 * 面试服务的选题/题目详情/知识检索全部经此客户端，不再直连题库域 Service/Mapper。
 */
@FeignClient(name = "arena-question-service", contextId = "questionServiceClient",
        path = "/api/internal", configuration = FeignInternalConfig.class)
public interface QuestionServiceClient {

    /** 题目详情（含参考答案，评估阶段用） */
    @GetMapping("/question/{id}")
    BaseResponse<Question> getQuestion(@PathVariable("id") Long id);

    /** 抽题：topic 优先（薄弱点驱动），否则按 mode/bankId 随机，排除已用题 */
    @PostMapping("/question/pick")
    BaseResponse<Question> pickQuestion(@RequestBody QuestionPickRequest request);

    /** 题目列表（MCP list_questions 用） */
    @GetMapping("/question/list")
    BaseResponse<List<Question>> listQuestions(@RequestParam(value = "keyword", required = false) String keyword,
                                               @RequestParam(value = "limit", defaultValue = "10") Integer limit);

    /** 混合检索 + 精排（retrieveKnowledge 工具用） */
    @PostMapping("/retrieval/hybrid")
    BaseResponse<List<RetrievalItem>> hybridRetrieve(@RequestBody RetrievalRequest request);

    /** 用户 FSRS 逾期/到期未复习题列表（模式 4 查漏出题用） */
    @GetMapping("/memory/overdue/{userId}")
    BaseResponse<List<OverdueQuestionItem>> getOverdueQuestions(
            @PathVariable("userId") Long userId,
            @RequestParam(value = "limit", defaultValue = "20") Integer limit);
}
