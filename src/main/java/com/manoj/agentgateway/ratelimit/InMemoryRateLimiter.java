package com.manoj.agentgateway.ratelimit;

import com.manoj.agentgateway.config.GatewayProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fixed-window rate limiter: at most {@code capacity} calls per key per
 * window. Simple and predictable; the known trade-off is a possible
 * 2x burst across a window boundary. Per-instance only: use the Redis
 * store ({@code gateway.rate-limit.store=redis}) when running replicas.
 */
@Component
@ConditionalOnProperty(prefix = "gateway.rate-limit", name = "store",
        havingValue = "memory", matchIfMissing = true)
public class InMemoryRateLimiter implements RateLimiter {

    private record Window(Instant start, AtomicInteger count) {
    }

    private final int capacity;
    private final Duration windowLength;
    private final Clock clock;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public InMemoryRateLimiter(GatewayProperties properties) {
        this(properties.rateLimit().capacity(),
                Duration.ofSeconds(properties.rateLimit().windowSeconds()),
                Clock.systemUTC());
    }

    InMemoryRateLimiter(int capacity, Duration windowLength, Clock clock) {
        this.capacity = capacity;
        this.windowLength = windowLength;
        this.clock = clock;
    }

    @Override
    public boolean tryAcquire(String key) {
        Instant now = clock.instant();
        Window window = windows.compute(key, (k, existing) -> {
            if (existing == null
                    || !now.isBefore(existing.start().plus(windowLength))) {
                return new Window(now, new AtomicInteger(0));
            }
            return existing;
        });
        return window.count().incrementAndGet() <= capacity;
    }
}
