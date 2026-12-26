package com.manoj.agentgateway.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests with a mocked Redis template: they verify the limiter's
 * decisions, key format and failure behaviour without needing a running
 * Redis. The Lua script itself (INCR + PEXPIRE atomicity) is exercised
 * against real Redis via docker compose.
 */
class RedisRateLimiterTest {

    private StringRedisTemplate redis;

    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
    }

    private RedisRateLimiter limiter(int capacity, boolean failOpen) {
        return new RedisRateLimiter(redis, capacity, Duration.ofMinutes(1),
                "gateway:ratelimit:", failOpen);
    }

    @SuppressWarnings("unchecked")
    private void stubCount(long count) {
        when(redis.execute(any(RedisScript.class), anyList(), any()))
                .thenReturn(count);
    }

    @Test
    void allowsCallsUpToCapacity() {
        stubCount(3);
        assertThat(limiter(3, false).tryAcquire("alice:ping")).isTrue();
    }

    @Test
    void deniesCallsOverCapacity() {
        stubCount(4);
        assertThat(limiter(3, false).tryAcquire("alice:ping")).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void usesPrefixedCallerToolKeyAndWindowMillis() {
        stubCount(1);

        limiter(30, false).tryAcquire("alice:ping");

        ArgumentCaptor<List<String>> keys =
                ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Object> windowMillis =
                ArgumentCaptor.forClass(Object.class);
        verify(redis).execute(any(RedisScript.class), keys.capture(),
                windowMillis.capture());
        assertThat(keys.getValue())
                .containsExactly("gateway:ratelimit:alice:ping");
        assertThat(windowMillis.getValue()).isEqualTo("60000");
    }

    @Test
    void failsClosedWhenRedisIsDownByDefault() {
        when(redis.execute(any(RedisScript.class), anyList(), any()))
                .thenThrow(new RedisConnectionFailureException("down"));

        assertThat(limiter(30, false).tryAcquire("alice:ping")).isFalse();
    }

    @Test
    void failsOpenWhenConfigured() {
        when(redis.execute(any(RedisScript.class), anyList(), any()))
                .thenThrow(new RedisConnectionFailureException("down"));

        assertThat(limiter(30, true).tryAcquire("alice:ping")).isTrue();
    }

    @Test
    void treatsMissingScriptResultAsRedisFailure() {
        when(redis.execute(any(RedisScript.class), anyList(), any()))
                .thenReturn(null);

        assertThat(limiter(30, false).tryAcquire("alice:ping")).isFalse();
        assertThat(limiter(30, true).tryAcquire("alice:ping")).isTrue();
    }
}
