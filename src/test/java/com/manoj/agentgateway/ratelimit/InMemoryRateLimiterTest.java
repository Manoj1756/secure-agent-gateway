package com.manoj.agentgateway.ratelimit;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class InMemoryRateLimiterTest {

    /** Test clock the test can advance by hand. */
    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    void allowsUpToCapacityThenBlocks() {
        InMemoryRateLimiter limiter = new InMemoryRateLimiter(
                3, Duration.ofMinutes(1),
                new MutableClock(Instant.parse("2026-01-01T00:00:00Z")));

        assertThat(limiter.tryAcquire("alice:ping")).isTrue();
        assertThat(limiter.tryAcquire("alice:ping")).isTrue();
        assertThat(limiter.tryAcquire("alice:ping")).isTrue();
        assertThat(limiter.tryAcquire("alice:ping")).isFalse();
    }

    @Test
    void limitsAreIndependentPerKey() {
        InMemoryRateLimiter limiter = new InMemoryRateLimiter(
                1, Duration.ofMinutes(1),
                new MutableClock(Instant.parse("2026-01-01T00:00:00Z")));

        assertThat(limiter.tryAcquire("alice:ping")).isTrue();
        assertThat(limiter.tryAcquire("alice:ping")).isFalse();
        assertThat(limiter.tryAcquire("bob:ping")).isTrue();
        assertThat(limiter.tryAcquire("alice:echo")).isTrue();
    }

    @Test
    void budgetResetsAfterWindowPasses() {
        MutableClock clock = new MutableClock(
                Instant.parse("2026-01-01T00:00:00Z"));
        InMemoryRateLimiter limiter = new InMemoryRateLimiter(
                1, Duration.ofMinutes(1), clock);

        assertThat(limiter.tryAcquire("alice:ping")).isTrue();
        assertThat(limiter.tryAcquire("alice:ping")).isFalse();

        clock.advance(Duration.ofSeconds(61));

        assertThat(limiter.tryAcquire("alice:ping")).isTrue();
    }
}
