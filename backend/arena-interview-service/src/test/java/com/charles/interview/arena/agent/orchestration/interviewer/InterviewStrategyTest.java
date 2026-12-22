package com.charles.interview.arena.agent.orchestration.interviewer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.charles.interview.arena.agent.client.JobServiceClient;
import com.charles.interview.arena.agent.client.JobServiceClient.JdSkill;
import com.charles.interview.arena.agent.client.JobServiceClient.TargetJobSnapshot;
import com.charles.interview.arena.agent.client.QuestionServiceClient;
import com.charles.interview.arena.agent.memory.MemoryFacade;
import com.charles.interview.arena.agent.memory.semantic.model.WeakPoint;
import com.charles.interview.arena.agent.orchestration.interviewer.strategy.InterviewContext;
import com.charles.interview.arena.agent.orchestration.interviewer.strategy.JdResumeInterviewStrategy;
import com.charles.interview.arena.agent.orchestration.interviewer.strategy.ResumeBankInterviewStrategy;
import com.charles.interview.arena.common.ResultUtils;
import com.charles.interview.arena.model.dto.internal.OverdueQuestionItem;

class InterviewStrategyTest {

    @Test
    void jdResumeStrategyPrioritizesHighWeightSkillGaps() {
        JobServiceClient jobClient = mock(JobServiceClient.class);
        when(jobClient.getTargetJob(1L)).thenReturn(new TargetJobSnapshot(
                "高级Java工程师", "字节跳动", "精通Kafka与Redis",
                List.of(
                        new JdSkill("Java", "精通", 5),
                        new JdSkill("Kafka", "精通", 5),
                        new JdSkill("Kubernetes", "熟悉", 3)),
                List.of("Java", "Spring Boot"),
                List.of("高并发秒杀系统：QPS 2万")));

        JdResumeInterviewStrategy strategy = new JdResumeInterviewStrategy(jobClient);
        InterviewContext ctx = strategy.buildContext(1L, null);

        assertEquals(3, ctx.mode());
        assertEquals(List.of("Kafka", "Kubernetes"), ctx.priorityTopics());
        assertTrue(ctx.contextPrompt().contains("字节跳动"));
        assertTrue(ctx.contextPrompt().contains("高并发秒杀系统"));
    }

    @Test
    void jdResumeStrategyDegradesGracefullyWhenNoTargetJob() {
        JobServiceClient jobClient = mock(JobServiceClient.class);
        when(jobClient.getTargetJob(2L)).thenReturn(null);

        JdResumeInterviewStrategy strategy = new JdResumeInterviewStrategy(jobClient);
        InterviewContext ctx = strategy.buildContext(2L, null);

        assertEquals(3, ctx.mode());
        assertTrue(ctx.priorityTopics().isEmpty());
        assertTrue(ctx.summary().contains("降级"));
    }

    @Test
    void resumeBankStrategyOrdersWeakPointsThenOverdueThenResumeSkills() {
        MemoryFacade memoryFacade = mock(MemoryFacade.class);
        QuestionServiceClient qClient = mock(QuestionServiceClient.class);
        JobServiceClient jobClient = mock(JobServiceClient.class);

        WeakPoint wp = new WeakPoint();
        wp.setTopic("JVM垃圾回收");
        wp.setAvgMastery(35);
        when(memoryFacade.retrievePersistentWeakPoints(1L)).thenReturn(List.of(wp));
        when(qClient.getOverdueQuestions(eq(1L), anyInt())).thenReturn(ResultUtils.success(List.of(
                new OverdueQuestionItem(101L, "HashMap扩容机制", 2, 3.0, 1, LocalDateTime.now().minusDays(2)))));
        when(jobClient.getTargetJob(1L)).thenReturn(new TargetJobSnapshot(
                "Java后端", "阿里", "", List.of(), List.of("Redis", "MySQL"), List.of()));

        ResumeBankInterviewStrategy strategy = new ResumeBankInterviewStrategy(memoryFacade, qClient, jobClient);
        InterviewContext ctx = strategy.buildContext(1L, null);

        assertEquals(4, ctx.mode());
        assertEquals(List.of(101L), ctx.priorityQuestionIds());
        assertEquals("JVM垃圾回收", ctx.priorityTopics().get(0));
        assertTrue(ctx.priorityTopics().contains("Redis"));
    }
}
