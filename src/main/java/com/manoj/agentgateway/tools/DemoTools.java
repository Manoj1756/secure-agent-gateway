package com.manoj.agentgateway.tools;

import com.manoj.agentgateway.model.Sensitivity;
import com.manoj.agentgateway.model.ToolDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * Built-in demo tools so the gateway works end to end out of the box.
 * Replace these with real integrations (internal APIs, databases, SaaS)
 * behind the same {@link GatewayTool} interface.
 *
 * <ul>
 *   <li>{@code ping} — read-only, role {@code agent-user}</li>
 *   <li>{@code echo} — read-only, scope {@code tools:echo}</li>
 *   <li>{@code delete_record} — SENSITIVE, role {@code agent-admin},
 *       and every call needs human approval. Simulated: deletes nothing.</li>
 * </ul>
 */
@Configuration
public class DemoTools {

    @Bean
    public GatewayTool pingTool() {
        ToolDefinition definition = new ToolDefinition(
                "ping",
                "Health check. Returns pong and the server time.",
                Map.of("type", "object", "properties", Map.of()),
                Set.of("agent-user"),
                Set.of(),
                Sensitivity.NORMAL);
        return new GatewayTool() {
            @Override
            public ToolDefinition definition() {
                return definition;
            }

            @Override
            public Object execute(Map<String, Object> arguments) {
                return Map.of("pong", true, "serverTime", Instant.now().toString());
            }
        };
    }

    @Bean
    public GatewayTool echoTool() {
        ToolDefinition definition = new ToolDefinition(
                "echo",
                "Echoes back the provided message.",
                Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "message", Map.of("type", "string")),
                        "required", java.util.List.of("message")),
                Set.of(),
                Set.of("tools:echo"),
                Sensitivity.NORMAL);
        return new GatewayTool() {
            @Override
            public ToolDefinition definition() {
                return definition;
            }

            @Override
            public Object execute(Map<String, Object> arguments) {
                Object message = arguments.getOrDefault("message", "");
                return Map.of("echo", String.valueOf(message));
            }
        };
    }

    @Bean
    public GatewayTool deleteRecordTool() {
        ToolDefinition definition = new ToolDefinition(
                "delete_record",
                "Deletes a record by id. Sensitive: requires human approval. "
                        + "Demo implementation is simulated and deletes nothing.",
                Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "recordId", Map.of("type", "string")),
                        "required", java.util.List.of("recordId")),
                Set.of("agent-admin"),
                Set.of(),
                Sensitivity.SENSITIVE);
        return new GatewayTool() {
            @Override
            public ToolDefinition definition() {
                return definition;
            }

            @Override
            public Object execute(Map<String, Object> arguments) {
                Object recordId = arguments.getOrDefault("recordId", "");
                return Map.of(
                        "deleted", true,
                        "recordId", String.valueOf(recordId),
                        "simulated", true);
            }
        };
    }
}
