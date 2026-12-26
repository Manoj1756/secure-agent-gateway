package com.manoj.agentgateway.web;

import com.manoj.agentgateway.approval.ApprovalService;
import com.manoj.agentgateway.audit.AuditService;
import com.manoj.agentgateway.model.CallerIdentity;
import com.manoj.agentgateway.observability.GatewayTelemetry;
import io.micrometer.observation.Observation;
import com.manoj.agentgateway.tools.GatewayTool;
import com.manoj.agentgateway.tools.ToolRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Human side of the approval workflow. Listing and deciding approvals
 * requires the {@code approver} role. Approving executes the stored tool
 * call exactly as the agent requested it and returns the output.
 *
 * <p>Approve/reject run under {@code gateway.approval.approve} /
 * {@code gateway.approval.reject} spans tagged with the outcome, and
 * feed the {@code gateway.approvals} counter. Note this is a separate
 * trace from the original {@code mcp.tools.call} that requested the
 * approval (a human acts later, in a new request); the approval id in
 * both audit entries links them.
 */
@RestController
@RequestMapping("/approvals")
public class ApprovalController {

    private final ApprovalService approvalService;
    private final ToolRegistry toolRegistry;
    private final AuditService auditService;
    private final CallerIdentityResolver identityResolver;
    private final GatewayTelemetry telemetry;

    public ApprovalController(ApprovalService approvalService,
                              ToolRegistry toolRegistry,
                              AuditService auditService,
                              CallerIdentityResolver identityResolver,
                              GatewayTelemetry telemetry) {
        this.approvalService = approvalService;
        this.toolRegistry = toolRegistry;
        this.auditService = auditService;
        this.identityResolver = identityResolver;
        this.telemetry = telemetry;
    }

    @GetMapping
    public ResponseEntity<?> list(HttpServletRequest request) {
        CallerIdentity caller = identityResolver.resolve(request);
        if (!caller.hasRole("approver")) {
            return forbidden();
        }
        List<Map<String, Object>> approvals = approvalService.list().stream()
                .map(this::describe)
                .toList();
        return ResponseEntity.ok(Map.of("approvals", approvals));
    }

    @PostMapping("/{id}/approve")
    public ResponseEntity<?> approve(@PathVariable String id,
                                     HttpServletRequest request) {
        long startedNanos = System.nanoTime();
        CallerIdentity caller = identityResolver.resolve(request);
        Observation observation = telemetry
                .newSpan("gateway.approval.approve")
                .highCardinalityKeyValue("caller.id", caller.subject())
                .start();
        try (Observation.Scope scope = observation.openScope()) {
            return doApprove(id, caller, startedNanos);
        } catch (RuntimeException e) {
            observation.error(e);
            throw e;
        } finally {
            observation.stop();
        }
    }

    private ResponseEntity<?> doApprove(String id, CallerIdentity caller,
                                        long startedNanos) {
        if (!caller.hasRole("approver")) {
            telemetry.tagCurrentSpan("gateway.outcome", "forbidden");
            telemetry.recordApprovalOutcome("forbidden", "unknown");
            return forbidden();
        }
        Optional<ApprovalService.ApprovalRequest> approved =
                approvalService.approve(id, caller.subject());
        if (approved.isEmpty()) {
            telemetry.tagCurrentSpan("gateway.outcome", "conflict");
            telemetry.recordApprovalOutcome("conflict", "unknown");
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "error", "Approval not found, already decided, or expired"));
        }
        ApprovalService.ApprovalRequest approval = approved.get();
        telemetry.tagCurrentSpan("tool.name", approval.toolName());
        GatewayTool tool = toolRegistry.find(approval.toolName())
                .orElseThrow(() -> new IllegalStateException(
                        "Approved tool no longer exists: " + approval.toolName()));
        Observation executeSpan = telemetry.newSpan("gateway.tool.execute")
                .lowCardinalityKeyValue("tool.name", approval.toolName())
                .start();
        Object output;
        try (Observation.Scope scope = executeSpan.openScope()) {
            output = tool.execute(approval.arguments());
        } catch (RuntimeException e) {
            executeSpan.error(e);
            throw e;
        } finally {
            executeSpan.stop();
        }
        telemetry.tagCurrentSpan("gateway.outcome", "approved");
        telemetry.recordApprovalOutcome("approved", approval.toolName());
        auditService.record(caller.subject(), "approvals/approve",
                approval.toolName(), "APPROVED_AND_EXECUTED",
                "approval " + approval.id() + " requested by "
                        + approval.requestedBy(),
                approval.arguments(),
                (System.nanoTime() - startedNanos) / 1_000_000);
        return ResponseEntity.ok(Map.of(
                "status", "approved_and_executed",
                "approvalId", approval.id(),
                "tool", approval.toolName(),
                "output", output));
    }

    @PostMapping("/{id}/reject")
    public ResponseEntity<?> reject(@PathVariable String id,
                                    HttpServletRequest request) {
        CallerIdentity caller = identityResolver.resolve(request);
        Observation observation = telemetry
                .newSpan("gateway.approval.reject")
                .highCardinalityKeyValue("caller.id", caller.subject())
                .start();
        try (Observation.Scope scope = observation.openScope()) {
            return doReject(id, caller);
        } catch (RuntimeException e) {
            observation.error(e);
            throw e;
        } finally {
            observation.stop();
        }
    }

    private ResponseEntity<?> doReject(String id, CallerIdentity caller) {
        if (!caller.hasRole("approver")) {
            telemetry.tagCurrentSpan("gateway.outcome", "forbidden");
            telemetry.recordApprovalOutcome("forbidden", "unknown");
            return forbidden();
        }
        Optional<ApprovalService.ApprovalRequest> rejected =
                approvalService.reject(id, caller.subject());
        if (rejected.isEmpty()) {
            telemetry.tagCurrentSpan("gateway.outcome", "conflict");
            telemetry.recordApprovalOutcome("conflict", "unknown");
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "error", "Approval not found, already decided, or expired"));
        }
        ApprovalService.ApprovalRequest approval = rejected.get();
        telemetry.tagCurrentSpan("tool.name", approval.toolName());
        telemetry.tagCurrentSpan("gateway.outcome", "rejected");
        telemetry.recordApprovalOutcome("rejected", approval.toolName());
        auditService.record(caller.subject(), "approvals/reject",
                approval.toolName(), "REJECTED",
                "approval " + approval.id() + " requested by "
                        + approval.requestedBy(),
                approval.arguments(), 0);
        return ResponseEntity.ok(Map.of(
                "status", "rejected",
                "approvalId", approval.id(),
                "tool", approval.toolName()));
    }

    private Map<String, Object> describe(ApprovalService.ApprovalRequest approval) {
        // Arguments are deliberately not exposed here; approvers see who
        // asked, for what tool, and when — matching the audit policy.
        // (A production UI would show a redacted argument summary.)
        return Map.of(
                "id", approval.id(),
                "tool", approval.toolName(),
                "requestedBy", approval.requestedBy(),
                "status", approval.status().name(),
                "createdAt", approval.createdAt().toString(),
                "expiresAt", approval.expiresAt().toString());
    }

    private ResponseEntity<Map<String, Object>> forbidden() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                "error", "The approver role is required"));
    }
}
