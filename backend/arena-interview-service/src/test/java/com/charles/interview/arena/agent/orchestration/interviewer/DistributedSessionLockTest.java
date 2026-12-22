package com.charles.interview.arena.agent.orchestration.interviewer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

class DistributedSessionLockTest {

    @Test
    void localFallbackLocksAndUnlocksCleanly() {
        DistributedSessionLock lock = new DistributedSessionLock((StringRedisTemplate) null);
        DistributedSessionLock.LockHandle handle = lock.tryLock(100L, 100);
        assertNotNull(handle);
        assertNull(handle.redisToken());
        assertNotNull(handle.localLock());
        lock.unlock(handle);
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisLockAcquiresWithTokenAndReleasesViaLua() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(eq("arena:lock:interview:session:42"), anyString(), any(Duration.class)))
                .thenReturn(true);
        when(redis.execute(any(RedisScript.class), anyList(), anyString())).thenReturn(1L);

        DistributedSessionLock lock = new DistributedSessionLock(redis);
        DistributedSessionLock.LockHandle handle = lock.tryLock(42L, 100);
        assertNotNull(handle);
        assertNotNull(handle.redisToken());

        lock.unlock(handle);
        verify(redis, times(1)).execute(any(RedisScript.class), anyList(), eq(handle.redisToken()));
    }
}
