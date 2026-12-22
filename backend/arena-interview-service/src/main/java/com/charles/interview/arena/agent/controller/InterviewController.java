package com.charles.interview.arena.agent.controller;

import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.charles.interview.arena.agent.orchestration.interviewer.InterviewService;
import com.charles.interview.arena.common.BaseResponse;
import com.charles.interview.arena.common.ErrorCode;
import com.charles.interview.arena.common.ResultUtils;
import com.charles.interview.arena.exception.ThrowUtils;
import com.charles.interview.arena.model.dto.interview.InterviewAnswerDTO;
import com.charles.interview.arena.model.dto.interview.InterviewStartDTO;
import com.charles.interview.arena.model.vo.InterviewAnswerVO;
import com.charles.interview.arena.model.vo.InterviewReportVO;
import com.charles.interview.arena.model.vo.InterviewSessionVO;
import com.charles.interview.arena.model.vo.InterviewStartVO;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * AI 面试控制器（支持 4 模式模拟面试 + 报告查询 + 历史列表）
 */
@Slf4j
@RestController
@RequestMapping("/api/interview")
@RequiredArgsConstructor
public class InterviewController {

    private final InterviewService interviewService;

    @PostMapping("/start")
    public BaseResponse<InterviewStartVO> start(@Valid @RequestBody InterviewStartDTO dto,
                                                HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        ThrowUtils.throwIf(userId == null, ErrorCode.NOT_LOGIN_ERROR, "未登录");
        return ResultUtils.success(interviewService.startInterview(dto, userId));
    }

    @PostMapping("/answer")
    public BaseResponse<InterviewAnswerVO> answer(@Valid @RequestBody InterviewAnswerDTO dto,
                                                  HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        ThrowUtils.throwIf(userId == null, ErrorCode.NOT_LOGIN_ERROR, "未登录");
        return ResultUtils.success(interviewService.answerInterview(dto, userId));
    }

    @PostMapping("/end/{sessionId}")
    public BaseResponse<Boolean> end(@PathVariable Long sessionId, HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        ThrowUtils.throwIf(userId == null, ErrorCode.NOT_LOGIN_ERROR, "未登录");
        return ResultUtils.success(interviewService.endInterview(sessionId, userId));
    }

    @GetMapping("/report/{sessionId}")
    public BaseResponse<InterviewReportVO> report(@PathVariable Long sessionId, HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        ThrowUtils.throwIf(userId == null, ErrorCode.NOT_LOGIN_ERROR, "未登录");
        return ResultUtils.success(interviewService.getReport(sessionId, userId));
    }

    @GetMapping("/history")
    public BaseResponse<List<InterviewSessionVO>> history(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        ThrowUtils.throwIf(userId == null, ErrorCode.NOT_LOGIN_ERROR, "未登录");
        return ResultUtils.success(interviewService.listHistory(userId));
    }
}
