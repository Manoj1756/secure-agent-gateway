package com.manoj.agentgateway.web;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.manoj.agentgateway.approval.ApprovalService;
import com.manoj.agentgateway.audit.AuditService;
import com.manoj.agentgateway.model.CallerIdentity;
import com.manoj.agentgateway.model.ToolDefinition;
import com.manoj.agentgateway.observability.GatewayTelemetry;
import com.manoj.agentgateway.policy.PolicyEngine;
import com.manoj.agentgateway.ratelimit.RateLimiter;
import com.manoj.agentgateway.tools.GatewayTool;
import com.manoj.agentgateway.tools.ToolRegistry;
import io.micrometer.observation.Observation;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * MCP-style JSON-RPC 2.0 endpoint.
 *
 * <p>Supports {@code tools/list} (filtered to what the caller may use) and
 * {@code tools/call}. Every call passes, in order: identity resolution,
 * tool lookup, per-caller+tool rate limiting, deny-by-default policy, and
 * — for sensitive tools — human approval. Every outcome is audited.
 *
 * <p>Each request runs under an {@code mcp.tools.list} /
 * {@code mcp.tools.call} span (child of Boot's HTTP server span, which
 * honours inbound W3C {@code traceparent}), with child spans for the
 * rate-limit check, policy decision, approval creation, tool execution
 * and audit publishing. Denials and rate-limit rejections are tagged as
 * {@code gateway.decision} outcomes, not span errors — see
 * {@link GatewayTelemetry} for the tagging/cardinality rules.
 */
@RestController
public class McpController {

    private final ToolRegistry toolRegistry;
    private final PolicyEngine policyEngine;
    private final ApprovalService approvalService;
    private final RateLimiter rateLimiter;
    private final AuditService auditService;
    private final CallerIdentityResolver identityResolver;
    private final ObjectMapper objectMapper;
    private final GatewayTelemetry telemetry;

    public McpController(ToolRegistry toolRegistry,
                         PolicyEngine policyEngine,
                         ApprovalService approvalService,
                         RateLimiter rateLimiter,
                         AuditService auditService,
                         CallerIdentityResolver identityResolver,
                         ObjectMapper objectMapper,
                         GatewayTelemetry telemetry) {
        this.toolRegistry = toolRegistry;
        this.policyEngine = policyEngine;
        this.approvalService = approvalService;
        this.rateLimiter = rateLimiter;
        this.auditService = auditService;
        this.identityResolver = identityResolver;
        this.objectMapper = objectMapper;
        this.telemetry = telemetry;
    }

    @PostMapping("/mcp")
    public ResponseEntity<Map<String, Object>> handle(
            @RequestBody JsonNode request, HttpServletRequest httpRequest) {
        long startedNanos = System.nanoTime();
        JsonNode id = request.get("id");
        String method = request.path("method").asText("");
        CallerIdentity caller = identityResolver.resolve(httpRequest);

        String spanName = switch (method) {
            case "tools/list" -> "mcp.tools.list";
            case "tools/call" -> "mcp.tools.call";
            default -> "mcp.request";
        };
        Observation observation = telemetry.newSpan(spanName)
                .lowCardinalityKeyValue("mcp.method",
                        method.isBlank() ? "unknown" : method)
                .highCardinalityKeyValue("caller.id", caller.subject());
        if ("tools/call".equals(method)) {
            String requestedTool =
                    request.path("params").path("name").asText("");
            observation.lowCardinalityKeyValue("tool.name",
                    requestedTool.isBlank() ? "unknown" : requestedTool);
        }
        observation.start();
        try (Observation.Scope scope = observation.openScope()) {
            return switch (method) {
                case "tools/list" -> toolsList(id, caller, startedNanos,
                        observation);
                case "tools/call" -> toolsCall(id, caller,
                        request.path("params"), startedNanos, observation);
                default -> {
                    observation.lowCardinalityKeyValue(
                            "gateway.decision", "METHOD_NOT_FOUND");
                    telemetry.tagCurrentSpan(
                            "gateway.decision", "METHOD_NOT_FOUND");
                    yield error(id, -32601,
                            "Method not found: " + method, null);
                }
            };
        } catch (RuntimeException e) {
            // Execution/system failure: this one is a span error.
            observation.error(e);
            throw e;
        } finally {
            observation.stop();
        }
    }

    private ResponseEntity<Map<String, Object>> toolsList(
            JsonNode id, CallerIdentity caller, long startedNanos,
            Observation observation) {
        List<Map<String, Object>> visibleTools = toolRegistry.all().stream()
                .filter(tool -> policyEngine.isVisibleTo(caller, tool.definition()))
                .map(tool -> describe(tool.definition()))
                .toList();
        observation.lowCardinalityKeyValue("gateway.decision", "ALLOW");
        telemetry.tagCurrentSpan("gateway.decision", "ALLOW");
        telemetry.recordToolsList(visibleTools.size());
        auditService.record(caller.subject(), "tools/list", null, "ALLOW",
                visibleTools.size() + " tools visible", null,
                elapsedMillis(startedNanos));
        return result(id, Map.of("tools", visibleTools));
    }

    private ResponseEntity<Map<String, Object>> toolsCall(
            JsonNode id, CallerIdentity caller, JsonNode params,
            long startedNanos, Observation observation) {
        String toolName = params.path("name").asText("");
        Map<String, Object> arguments = toArgumentMap(params.get("arguments"));

        Optional<GatewayTool> maybeTool = toolRegistry.find(toolName);
        if (maybeTool.isEmpty()) {
            // Bucket caller-supplied names in metrics to bound
            // cardinality; the span/audit keep the requested name.
            return finishCall(id, caller, toolName, "unknown", "DENY",
                    "unknown tool", arguments, startedNanos, observation,
                    () -> error(id, -32602,
                            "Unknown tool: " + toolName, null));
        }
        GatewayTool tool = maybeTool.get();
        observation.lowCardinalityKeyValue("tool.sensitivity",
                tool.definition().sensitivity().name());
        telemetry.tagCurrentSpan("tool.sensitivity",
                tool.definition().sensitivity().name());

        boolean withinLimit = traced("gateway.rate_limit.check",
                child -> child.lowCardinalityKeyValue("tool.name", toolName),
                () -> {
                    boolean allowed = rateLimiter.tryAcquire(
                            caller.subject() + ":" + toolName);
                    telemetry.tagCurrentSpan("gateway.outcome",
                            allowed ? "allowed" : "rejected");
                    return allowed;
                });
        if (!withinLimit) {
            telemetry.recordRateLimitRejection(toolName);
            return finishCall(id, caller, toolName, toolName,
                    "RATE_LIMITED", "rate limit exceeded", arguments,
                    startedNanos, observation,
                    () -> error(id, -32029,
                            "Rate limit exceeded for tool " + toolName,
                            Map.of("decision", "RATE_LIMITED")));
        }

        PolicyEngine.PolicyResult policy = traced(
                "gateway.policy.decision",
                child -> child.lowCardinalityKeyValue("tool.name", toolName),
                () -> {
                    PolicyEngine.PolicyResult result =
                            policyEngine.decide(caller, tool.definition());
                    telemetry.tagCurrentSpan("gateway.decision",
                            result.decision().name());
                    return result;
                });
        switch (policy.decision()) {
            case DENY -> {
                return finishCall(id, caller, toolName, toolName, "DENY",
                        policy.reason(), arguments, startedNanos,
                        observation,
                        () -> error(id, -32001,
                                "Forbidden: " + policy.reason(),
                                Map.of("decision", "DENY")));
            }
            case APPROVAL_REQUIRED -> {
                ApprovalService.ApprovalRequest approval = traced(
                        "gateway.approval.create",
                        child -> child.lowCardinalityKeyValue(
                                "tool.name", toolName),
                        () -> approvalService.create(
                                toolName, caller.subject(), arguments));
                telemetry.recordApprovalOutcome("requested", toolName);
                return finishCall(id, caller, toolName, toolName,
                        "APPROVAL_REQUIRED",
                        "pending approval " + approval.id(), arguments,
                        startedNanos, observation,
                        () -> result(id, Map.of(
                                "status", "approval_required",
                                "approvalId", approval.id(),
                                "tool", toolName,
                                "expiresAt", approval.expiresAt().toString(),
                                "message", "A human approver must approve "
                                        + "this call via POST /approvals/"
                                        + approval.id() + "/approve")));
            }
            case ALLOW -> {
                Object output = traced("gateway.tool.execute",
                        child -> child.lowCardinalityKeyValue(
                                "tool.name", toolName),
                        () -> tool.execute(arguments));
                return finishCall(id, caller, toolName, toolName, "ALLOW",
                        "executed", arguments, startedNanos, observation,
                        () -> result(id, Map.of(
                                "status", "ok",
                                "tool", toolName,
                                "output", output)));
            }
        }
        throw new IllegalStateException("Unhandled policy decision");
    }

    /**
     * Tag the call span with the decision, record metrics, audit, and
     * build the response. Denials/rejections arrive here too: they are
     * outcomes, not span errors.
     */
    private ResponseEntity<Map<String, Object>> finishCall(
            JsonNode id, CallerIdentity caller, String toolName,
            String metricTool, String decision, String detail,
            Map<String, Object> arguments, long startedNanos,
            Observation observation,
            Supplier<ResponseEntity<Map<String, Object>>> response) {
        observation.lowCardinalityKeyValue("gateway.decision", decision);
        telemetry.tagCurrentSpan("gateway.decision", decision);
        long durationMillis = elapsedMillis(startedNanos);
        telemetry.recordToolCall(metricTool, decision, durationMillis);
        auditService.record(caller.subject(), "tools/call", toolName,
                decision, detail, arguments, durationMillis);
        return response.get();
    }

    /** Run {@code action} under a child span of the current scope. */
    private <T> T traced(String name,
                         java.util.function.Consumer<Observation> tagger,
                         Supplier<T> action) {
        Observation child = telemetry.newSpan(name);
        tagger.accept(child);
        child.start();
        try (Observation.Scope scope = child.openScope()) {
            return action.get();
        } catch (RuntimeException e) {
            child.error(e);
            throw e;
        } finally {
            child.stop();
        }
    }

    private Map<String, Object> describe(ToolDefinition definition) {
        Map<String, Object> described = new LinkedHashMap<>();
        described.put("name", definition.name());
        described.put("description", definition.description());
        described.put("inputSchema", definition.inputSchema());
        described.put("sensitivity", definition.sensitivity().name());
        return described;
    }

    private Map<String, Object> toArgumentMap(JsonNode argumentsNode) {
        if (argumentsNode == null || argumentsNode.isNull()
                || !argumentsNode.isObject()) {
            return Map.of();
        }
        return objectMapper.convertValue(argumentsNode,
                new TypeReference<Map<String, Object>>() {
                });
    }

    private ResponseEntity<Map<String, Object>> result(JsonNode id, Object result) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", id);
        body.put("result", result);
        return ResponseEntity.ok(body);
    }

    private ResponseEntity<Map<String, Object>> error(
            JsonNode id, int code, String message, Map<String, Object> data) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        if (data != null) {
            error.put("data", data);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", id);
        body.put("error", error);
        return ResponseEntity.ok(body);
    }

    private long elapsedMillis(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }
}
