package com.manoj.agentgateway.ratelimit;

import com.manoj.agentgateway.config.GatewayProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * Redis-backed fixed-window rate limiter, safe to share across gateway
 * replicas: every replica counts against the same key, so the limit is
 * global rather than per-instance.
 *
 * <p>The increment and the expiry are done by a single Lua script so they
 * are atomic. Doing INCR and PEXPIRE as two client calls would leave a
 * race: if the process died (or another replica interleaved) between
 * them, the key could exist with no TTL and the caller would be limited
 * forever. The script also re-arms the TTL if it ever finds the key
 * without one, for the same reason.
 *
 * <p>Failure behaviour is configurable via
 * {@code gateway.rate-limit.fail-open}. The default is fail-closed
 * ({@code false}): if Redis is unreachable the call is denied. For a
 * security gateway that is the safer default — an attacker who can knock
 * out Redis should not thereby remove throttling from sensitive tools.
 * The trade-off is availability: a Redis outage blocks all tool calls.
 * Operators who prefer availability can set fail-open to {@code true};
 * identity, RBAC and human approval are still enforced either way, only
 * throttling is lost. Redis errors are always logged at ERROR.
 */
@Component
@ConditionalOnProperty(prefix = "gateway.rate-limit", name = "store",
        havingValue = "redis")
public class RedisRateLimiter implements RateLimiter {

    private static final Logger log =
            LoggerFactory.getLogger(RedisRateLimiter.class);

    /**
     * KEYS[1] = bucket key, ARGV[1] = window length in milliseconds.
     * Returns the call count in the current window (1 on the first call).
     */
    static final RedisScript<Long> INCREMENT_SCRIPT = new DefaultRedisScript<>("""
            local current = redis.call('INCR', KEYS[1])
            if current == 1 or redis.call('PTTL', KEYS[1]) == -1 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return current
            """, Long.class);

    private final StringRedisTemplate redis;
    private final int capacity;
    private final Duration windowLength;
    private final String keyPrefix;
    private final boolean failOpen;

    public RedisRateLimiter(StringRedisTemplate redis,
                            GatewayProperties properties) {
        this(redis,
                properties.rateLimit().capacity(),
                Duration.ofSeconds(properties.rateLimit().windowSeconds()),
                properties.rateLimit().keyPrefix(),
                properties.rateLimit().failOpen());
    }

    RedisRateLimiter(StringRedisTemplate redis, int capacity,
                     Duration windowLength, String keyPrefix,
                     boolean failOpen) {
        this.redis = redis;
        this.capacity = capacity;
        this.windowLength = windowLength;
        this.keyPrefix = keyPrefix;
        this.failOpen = failOpen;
    }

    @Override
    public boolean tryAcquire(String key) {
        String redisKey = keyPrefix + key;
        try {
            Long count = redis.execute(INCREMENT_SCRIPT, List.of(redisKey),
                    String.valueOf(windowLength.toMillis()));
            if (count == null) {
                throw new IllegalStateException(
                        "Redis rate-limit script returned no result");
            }
            return count <= capacity;
        } catch (RuntimeException e) {
            // Loud on purpose: silently losing (or blocking on) the rate
            // limiter is exactly the kind of failure operators must see.
            log.error("Redis rate limiter failed for key '{}'; {}",
                    redisKey,
                    failOpen ? "failing OPEN (call allowed, unthrottled)"
                            : "failing CLOSED (call denied)", e);
            return failOpen;
        }
    }
}
