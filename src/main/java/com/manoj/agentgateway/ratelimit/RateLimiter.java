package com.manoj.agentgateway.ratelimit;

/**
 * Per-key rate limiting. Two implementations ship: in-memory (default,
 * single instance) and Redis-backed (atomic Lua INCR + PEXPIRE, shared
 * across replicas), selected by {@code gateway.rate-limit.store}.
 */
public interface RateLimiter {

    /**
     * @param key bucket key, typically {@code callerSubject + ":" + toolName}
     * @return true if the call is within budget and has been counted
     */
    boolean tryAcquire(String key);
}
