package com.manoj.agentgateway.tools;

import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Registry of every tool the gateway exposes, keyed by tool name. */
@Component
public class ToolRegistry {

    private final Map<String, GatewayTool> toolsByName = new LinkedHashMap<>();

    public ToolRegistry(List<GatewayTool> tools) {
        for (GatewayTool tool : tools) {
            String name = tool.definition().name();
            if (toolsByName.putIfAbsent(name, tool) != null) {
                throw new IllegalStateException("Duplicate tool name: " + name);
            }
        }
    }

    public Optional<GatewayTool> find(String name) {
        return Optional.ofNullable(toolsByName.get(name));
    }

    public Collection<GatewayTool> all() {
        return toolsByName.values();
    }
}
