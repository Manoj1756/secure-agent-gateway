package com.manoj.agentgateway.policy;

import com.manoj.agentgateway.model.CallerIdentity;
import com.manoj.agentgateway.model.Sensitivity;
import com.manoj.agentgateway.model.ToolDefinition;
import org.springframework.stereotype.Component;

/**
 * Deny-by-default, per-tool authorization.
 *
 * <p>Pure logic with no I/O, so it is trivially unit-testable and can later
 * be swapped for a policy-as-code engine (OPA/Cedar) behind the same API.
 */
@Component
public class PolicyEngine {

    public enum Decision {
        ALLOW,
        DENY,
        APPROVAL_REQUIRED
    }

    public record PolicyResult(Decision decision, String reason) {
    }

    /**
     * Decide whether {@code caller} may invoke {@code tool} right now.
     * Sensitive tools return APPROVAL_REQUIRED even for authorised callers.
     */
    public PolicyResult decide(CallerIdentity caller, ToolDefinition tool) {
        if (!isAuthorised(caller, tool)) {
            return new PolicyResult(Decision.DENY,
                    "caller lacks a required role " + tool.requiredRoles()
                            + " or scope " + tool.requiredScopes());
        }
        if (tool.sensitivity() == Sensitivity.SENSITIVE) {
            return new PolicyResult(Decision.APPROVAL_REQUIRED,
                    "sensitive tool requires human approval");
        }
        return new PolicyResult(Decision.ALLOW, "authorised");
    }

    /** True if the caller holds any required role or scope for the tool. */
    public boolean isAuthorised(CallerIdentity caller, ToolDefinition tool) {
        boolean roleOk = tool.requiredRoles().stream().anyMatch(caller::hasRole);
        boolean scopeOk = tool.requiredScopes().stream().anyMatch(caller::hasScope);
        return roleOk || scopeOk;
    }

    /** True if the tool should appear in tools/list for this caller. */
    public boolean isVisibleTo(CallerIdentity caller, ToolDefinition tool) {
        return decide(caller, tool).decision() != Decision.DENY;
    }
}
