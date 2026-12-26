package com.manoj.agentgateway.model;

import java.util.Map;
import java.util.Set;

/**
 * Static description of a tool the gateway can expose to agents.
 * A caller may use the tool only if they hold at least one of
 * {@code requiredRoles} or at least one of {@code requiredScopes}
 * (deny by default: an empty requirement set means nobody may call it,
 * unless the tool is explicitly public).
 */
public record ToolDefinition(
        String name,
        String description,
        Map<String, Object> inputSchema,
        Set<String> requiredRoles,
        Set<String> requiredScopes,
        Sensitivity sensitivity) {

    public ToolDefinition {
        requiredRoles = requiredRoles == null ? Set.of() : Set.copyOf(requiredRoles);
        requiredScopes = requiredScopes == null ? Set.of() : Set.copyOf(requiredScopes);
        sensitivity = sensitivity == null ? Sensitivity.NORMAL : sensitivity;
    }
}
