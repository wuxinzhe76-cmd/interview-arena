package com.charles.interview.arena.agent.orchestration.interviewer;

import java.util.List;

import org.springframework.stereotype.Service;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.charles.interview.arena.common.ErrorCode;
import com.charles.interview.arena.exception.ThrowUtils;
import com.charles.interview.arena.mapper.InterviewSessionMapper;
import com.charles.interview.arena.model.dto.interview.InterviewAnswerDTO;
import com.charles.interview.arena.model.dto.interview.InterviewStartDTO;
import com.charles.interview.arena.model.entity.InterviewSession;
import com.charles.interview.arena.model.vo.InterviewAnswerVO;
import com.charles.interview.arena.model.vo.InterviewReportVO;
import com.charles.interview.arena.model.vo.InterviewSessionVO;
import com.charles.interview.arena.model.vo.InterviewStartVO;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
public class InterviewServiceImpl extends ServiceImpl<InterviewSessionMapper, InterviewSession>
        implements InterviewService {

    private final InterviewOrchestrator orchestrator;

    @Override
    public InterviewStartVO startInterview(InterviewStartDTO dto, Long userId) {
        ThrowUtils.throwIf(dto.getMode() == null, ErrorCode.PARAMS_ERROR, "面试模式不能为空");
        ThrowUtils.throwIf(dto.getMode() == 1 && dto.getBankId() == null,
                ErrorCode.PARAMS_ERROR, "指定题库模式下 bankId 不能为空");
        return orchestrator.startInterview(dto, userId);
    }

    @Override
    public InterviewAnswerVO answerInterview(InterviewAnswerDTO dto, Long userId) {
        ThrowUtils.throwIf(dto.getSessionId() == null, ErrorCode.PARAMS_ERROR, "sessionId 不能为空");
        ThrowUtils.throwIf(dto.getAnswer() == null || dto.getAnswer().isBlank(),
                ErrorCode.PARAMS_ERROR, "回答内容不能为空");
        return orchestrator.answerInterview(dto, userId);
    }

    @Override
    public Boolean endInterview(Long sessionId, Long userId) {
        ThrowUtils.throwIf(sessionId == null, ErrorCode.PARAMS_ERROR, "sessionId 不能为空");
        return orchestrator.endInterview(sessionId, userId);
    }

    @Override
    public InterviewReportVO getReport(Long sessionId, Long userId) {
        ThrowUtils.throwIf(sessionId == null, ErrorCode.PARAMS_ERROR, "sessionId 不能为空");
        return orchestrator.getReport(sessionId, userId);
    }

    @Override
    public List<InterviewSessionVO> listHistory(Long userId) {
        return orchestrator.listHistory(userId);
    }
}
