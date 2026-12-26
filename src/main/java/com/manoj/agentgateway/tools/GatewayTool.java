package com.manoj.agentgateway.tools;

import com.manoj.agentgateway.model.ToolDefinition;

import java.util.Map;

/**
 * A tool an AI agent can call through the gateway. Implementations declare
 * their access requirements up front; the gateway enforces them before
 * {@link #execute} is ever reached.
 */
public interface GatewayTool {

    ToolDefinition definition();

    /**
     * Run the tool. Arguments have already passed identity, policy,
     * rate-limit and (for sensitive tools) human-approval checks.
     *
     * @return a JSON-serialisable result
     */
    Object execute(Map<String, Object> arguments);
}
