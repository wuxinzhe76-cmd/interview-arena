package com.charles.interview.arena.memory.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.charles.interview.arena.mapper.QuestionMapper;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewOutcome;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewSessionAnswerVO;
import com.charles.interview.arena.memory.model.MemoryDtos.ReviewSessionStartVO;
import com.charles.interview.arena.memory.observation.ReviewPromptAssembler;
import com.charles.interview.arena.model.entity.Question;
import com.charles.interview.arena.model.entity.UserMemoryCard;
import com.fasterxml.jackson.databind.ObjectMapper;

class ReviewSessionServiceTest {

    @Test
    void returnsEmptyWhenNoDueCards() {
        MemoryCardService cardService = mock(MemoryCardService.class);
        when(cardService.dueCards(1L, 10)).thenReturn(List.of());

        ReviewSessionService service = new ReviewSessionService(
                cardService, mock(AnswerScoreService.class), mock(QuestionMapper.class),
                null, new ReviewPromptAssembler(), null, null, new ObjectMapper());

        ReviewSessionStartVO start = service.startSession(1L, 10);
        assertTrue(start.empty());
        assertEquals(0, start.total());
        assertNull(start.sessionId());
    }

    @Test
    void progressesThroughQueueAndCompletesWithAverageScore() {
        MemoryCardService cardService = mock(MemoryCardService.class);
        AnswerScoreService scoreService = mock(AnswerScoreService.class);
        QuestionMapper questionMapper = mock(QuestionMapper.class);

        UserMemoryCard c1 = new UserMemoryCard();
        c1.setQuestionId(10L);
        UserMemoryCard c2 = new UserMemoryCard();
        c2.setQuestionId(20L);
        when(cardService.dueCards(1L, 5)).thenReturn(List.of(c1, c2));

        Question q1 = new Question();
        q1.setId(10L);
        q1.setTitle("HashMap 扩容机制");
        Question q2 = new Question();
        q2.setId(20L);
        q2.setTitle("Redis 持久化机制");
        when(questionMapper.selectById(10L)).thenReturn(q1);
        when(questionMapper.selectById(20L)).thenReturn(q2);

        when(scoreService.score(eq(q1), anyString()))
                .thenReturn(new AnswerScoreService.ScoreResult(80, "很好", List.of("2倍扩容"), List.of()));
        when(scoreService.score(eq(q2), anyString()))
                .thenReturn(new AnswerScoreService.ScoreResult(60, "遗漏AOF重写", List.of("RDB"), List.of("AOF")));

        when(cardService.recordAnswerReview(eq(1L), anyLong(), anyInt(), anyInt(), anyString(), anyString(), anyString()))
                .thenReturn(new ReviewOutcome(2, 4.5, 5.0, 4, LocalDateTime.now().plusDays(4), "a1"));

        ReviewSessionService service = new ReviewSessionService(
                cardService, scoreService, questionMapper,
                null, new ReviewPromptAssembler(), null, null, new ObjectMapper());

        ReviewSessionStartVO start = service.startSession(1L, 5);
        assertFalse(start.empty());
        assertEquals(2, start.total());
        assertEquals(10L, start.currentQuestion().questionId());

        ReviewSessionAnswerVO firstAns = service.submitAnswer(1L, start.sessionId(), "2倍扩容并迁移链表红黑树", 35);
        assertFalse(firstAns.completed());
        assertEquals(1, firstAns.completedCount());
        assertNotNull(firstAns.nextQuestion());
        assertEquals(20L, firstAns.nextQuestion().questionId());

        ReviewSessionAnswerVO secondAns = service.submitAnswer(1L, start.sessionId(), "RDB快照和AOF日志", 40);
        assertTrue(secondAns.completed());
        assertEquals(2, secondAns.completedCount());
        assertEquals(70.0, secondAns.avgScore());
        assertNull(secondAns.nextQuestion());
    }
}
