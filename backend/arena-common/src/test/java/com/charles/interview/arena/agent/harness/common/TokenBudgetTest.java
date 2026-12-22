package com.charles.interview.arena.agent.harness.common;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class TokenBudgetTest {

    @Test
    void localModeIsolatesSessionsAndResetsRounds() {
        TokenBudget budget = new TokenBudget(1000, 400, 200);

        assertTrue(budget.tryConsume("s1", 150));
        assertFalse(budget.tryConsume("s1", 100)); // 超过单轮 200
        assertTrue(budget.tryConsume("s2", 150));  // s2 独立不受 s1 影响

        budget.resetRound("s1");
        assertEquals(0, budget.getRoundConsumed("s1"));
        assertTrue(budget.tryConsume("s1", 150));  // s1 累计 300 < 400
        assertFalse(budget.tryConsume("s1", 150)); // 300 + 150 > 会话上限 400

        budget.clearSession("s1");
        assertEquals(0, budget.getSessionConsumed("s1"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisLuaModeDelegatesToScriptAndFallsBackOnError() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1L)
                .thenReturn(-2L)
                .thenThrow(new RuntimeException("redis timeout"));

        TokenBudget budget = new TokenBudget(1000, 400, 200, redis);
        assertTrue(budget.tryConsume("s1", 100));
        assertFalse(budget.tryConsume("s1", 100)); // Lua 返回 -2 会话超限
        // 第三次 Redis 异常 -> 自动降级本地模式仍可正常扣减
        assertTrue(budget.tryConsume("s1", 100));
        verify(redis, times(3)).execute(any(RedisScript.class), any(List.class), any(), any(), any(), any(), any(), any());
    }
}
