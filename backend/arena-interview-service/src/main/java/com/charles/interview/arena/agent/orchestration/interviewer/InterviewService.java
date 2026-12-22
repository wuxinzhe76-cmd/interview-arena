package com.charles.interview.arena.agent.orchestration.interviewer;

import java.util.List;

import com.baomidou.mybatisplus.extension.service.IService;
import com.charles.interview.arena.model.dto.interview.InterviewAnswerDTO;
import com.charles.interview.arena.model.dto.interview.InterviewStartDTO;
import com.charles.interview.arena.model.entity.InterviewSession;
import com.charles.interview.arena.model.vo.InterviewAnswerVO;
import com.charles.interview.arena.model.vo.InterviewReportVO;
import com.charles.interview.arena.model.vo.InterviewSessionVO;
import com.charles.interview.arena.model.vo.InterviewStartVO;

public interface InterviewService extends IService<InterviewSession> {

    InterviewStartVO startInterview(InterviewStartDTO dto, Long userId);

    InterviewAnswerVO answerInterview(InterviewAnswerDTO dto, Long userId);

    Boolean endInterview(Long sessionId, Long userId);

    InterviewReportVO getReport(Long sessionId, Long userId);

    List<InterviewSessionVO> listHistory(Long userId);
}
