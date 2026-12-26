package com.manoj.agentgateway.approval;

import com.manoj.agentgateway.config.GatewayProperties;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Human-approval workflow for sensitive tool calls.
 *
 * <p>When an agent calls a SENSITIVE tool, the gateway stores a pending
 * approval instead of executing. A human with the {@code approver} role
 * approves or rejects it; only then does the call run. Storage is
 * in-memory for the MVP — swap for a database table in production so
 * approvals survive restarts and can be shared across replicas.
 */
@Service
public class ApprovalService {

    public enum Status {
        PENDING,
        APPROVED,
        REJECTED,
        EXPIRED
    }

    /**
     * One pending (or decided) sensitive tool call. Arguments are kept so
     * the approved call can execute exactly as requested; they are never
     * written to the audit log (only their hash is).
     */
    public record ApprovalRequest(
            String id,
            String toolName,
            String requestedBy,
            Map<String, Object> arguments,
            Status status,
            Instant createdAt,
            Instant expiresAt,
            String decidedBy) {

        ApprovalRequest withDecision(Status newStatus, String decider) {
            return new ApprovalRequest(id, toolName, requestedBy, arguments,
                    newStatus, createdAt, expiresAt, decider);
        }
    }

    private final Map<String, ApprovalRequest> requests = new ConcurrentHashMap<>();
    private final Duration ttl;

    public ApprovalService(GatewayProperties properties) {
        this.ttl = Duration.ofMinutes(properties.approval().ttlMinutes());
    }

    public ApprovalRequest create(String toolName, String requestedBy,
                                  Map<String, Object> arguments) {
        Instant now = Instant.now();
        ApprovalRequest request = new ApprovalRequest(
                UUID.randomUUID().toString(),
                toolName,
                requestedBy,
                Map.copyOf(arguments),
                Status.PENDING,
                now,
                now.plus(ttl),
                null);
        requests.put(request.id(), request);
        return request;
    }

    public List<ApprovalRequest> list() {
        return requests.values().stream()
                .map(this::expireIfNeeded)
                .sorted(Comparator.comparing(ApprovalRequest::createdAt).reversed())
                .toList();
    }

    public Optional<ApprovalRequest> find(String id) {
        ApprovalRequest request = requests.get(id);
        return request == null ? Optional.empty() : Optional.of(expireIfNeeded(request));
    }

    /**
     * Mark a pending request approved.
     *
     * @return the updated request, or empty if it does not exist, already
     *         decided, or expired
     */
    public Optional<ApprovalRequest> approve(String id, String approver) {
        return decide(id, Status.APPROVED, approver);
    }

    public Optional<ApprovalRequest> reject(String id, String approver) {
        return decide(id, Status.REJECTED, approver);
    }

    private Optional<ApprovalRequest> decide(String id, Status decision, String decider) {
        ApprovalRequest current = requests.get(id);
        if (current == null) {
            return Optional.empty();
        }
        current = expireIfNeeded(current);
        if (current.status() != Status.PENDING) {
            return Optional.empty();
        }
        ApprovalRequest updated = current.withDecision(decision, decider);
        // Only one decider wins if two humans act at the same time.
        return requests.replace(id, current, updated)
                ? Optional.of(updated)
                : Optional.empty();
    }

    private ApprovalRequest expireIfNeeded(ApprovalRequest request) {
        if (request.status() == Status.PENDING
                && Instant.now().isAfter(request.expiresAt())) {
            ApprovalRequest expired = request.withDecision(Status.EXPIRED, null);
            requests.replace(request.id(), request, expired);
            return expired;
        }
        return request;
    }
}
