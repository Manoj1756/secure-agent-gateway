package com.manoj.agentgateway.audit;

/**
 * Seam for streaming audit entries to an external sink (e.g. Kafka).
 *
 * <p>{@link AuditService} always records locally first, then hands the
 * same entry to every publisher bean present. When no publisher is
 * configured (the default), audit stays purely in-memory and
 * {@code GET /audit} is the only view. Implementations must never
 * receive argument values — {@link AuditService.AuditEntry} carries
 * only their SHA-256 hash.
 */
public interface AuditPublisher {

    void publish(AuditService.AuditEntry entry);
}
