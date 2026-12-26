package com.manoj.agentgateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Gateway settings bound from the {@code gateway.*} properties.
 *
 * @param demoMode  when true, identity is read from X-Demo-* headers and JWT
 *                  validation is disabled. Local development only.
 * @param rateLimit fixed-window rate limit settings (per caller + tool)
 * @param audit     in-memory audit log settings
 * @param approval  human-approval settings
 */
@ConfigurationProperties(prefix = "gateway")
public record GatewayProperties(
        boolean demoMode,
        RateLimit rateLimit,
        Audit audit,
        Approval approval) {

    /**
     * @param capacity      calls allowed per caller + tool per window
     * @param windowSeconds fixed-window length
     * @param store         {@code memory} (single instance, default) or
     *                      {@code redis} (shared across replicas)
     * @param keyPrefix     Redis key prefix (redis store only)
     * @param failOpen      redis store only: allow calls when Redis is
     *                      unreachable. Default false = fail closed, the
     *                      safer choice for a security gateway.
     */
    public record RateLimit(int capacity, long windowSeconds, String store,
                            String keyPrefix, boolean failOpen) {

        public RateLimit {
            if (capacity <= 0) {
                throw new IllegalArgumentException(
                        "gateway.rate-limit.capacity must be positive");
            }
            if (windowSeconds <= 0) {
                throw new IllegalArgumentException(
                        "gateway.rate-limit.window-seconds must be positive");
            }
            store = (store == null || store.isBlank())
                    ? "memory" : store.trim().toLowerCase();
            if (!store.equals("memory") && !store.equals("redis")) {
                throw new IllegalArgumentException(
                        "gateway.rate-limit.store must be 'memory' or "
                                + "'redis', was '" + store + "'");
            }
            keyPrefix = (keyPrefix == null || keyPrefix.isBlank())
                    ? "gateway:ratelimit:" : keyPrefix;
        }

        /** Defaults: in-memory store, fail closed. */
        public RateLimit(int capacity, long windowSeconds) {
            this(capacity, windowSeconds, "memory",
                    "gateway:ratelimit:", false);
        }
    }

    /**
     * @param maxEntries in-memory audit ring size
     * @param kafka      optional Kafka audit streaming (off by default)
     */
    public record Audit(int maxEntries, Kafka kafka) {

        public Audit {
            if (maxEntries <= 0) {
                throw new IllegalArgumentException(
                        "gateway.audit.max-entries must be positive");
            }
            kafka = (kafka == null) ? Kafka.disabled() : kafka;
        }

        /** Defaults: local audit only, no Kafka streaming. */
        public Audit(int maxEntries) {
            this(maxEntries, Kafka.disabled());
        }

        /**
         * @param enabled     stream audit events to Kafka
         * @param topic       destination topic
         * @param failOnError strict mode: await the send and surface
         *                    failures. Default false = log and swallow,
         *                    so publishing never breaks tool calls.
         */
        public record Kafka(boolean enabled, String topic,
                            boolean failOnError) {

            public Kafka {
                topic = (topic == null || topic.isBlank())
                        ? "gateway.audit.events" : topic.trim();
            }

            static Kafka disabled() {
                return new Kafka(false, "gateway.audit.events", false);
            }
        }
    }

    public record Approval(long ttlMinutes) {
    }
}
