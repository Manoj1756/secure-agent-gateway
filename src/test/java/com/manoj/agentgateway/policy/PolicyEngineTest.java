package com.manoj.agentgateway.policy;

import com.manoj.agentgateway.model.CallerIdentity;
import com.manoj.agentgateway.model.Sensitivity;
import com.manoj.agentgateway.model.ToolDefinition;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class PolicyEngineTest {

    private final PolicyEngine policy = new PolicyEngine();

    private ToolDefinition tool(Set<String> roles, Set<String> scopes,
                                Sensitivity sensitivity) {
        return new ToolDefinition("demo", "demo tool", Map.of(),
                roles, scopes, sensitivity);
    }

    @Test
    void allowsCallerWithRequiredRole() {
        CallerIdentity caller = new CallerIdentity("alice",
                Set.of("agent-user"), Set.of());
        ToolDefinition tool = tool(Set.of("agent-user"), Set.of(),
                Sensitivity.NORMAL);

        assertThat(policy.decide(caller, tool).decision())
                .isEqualTo(PolicyEngine.Decision.ALLOW);
    }

    @Test
    void allowsCallerWithRequiredScope() {
        CallerIdentity caller = new CallerIdentity("agent-1",
                Set.of(), Set.of("tools:echo"));
        ToolDefinition tool = tool(Set.of(), Set.of("tools:echo"),
                Sensitivity.NORMAL);

        assertThat(policy.decide(caller, tool).decision())
                .isEqualTo(PolicyEngine.Decision.ALLOW);
    }

    @Test
    void deniesCallerWithoutRoleOrScope() {
        CallerIdentity caller = new CallerIdentity("mallory",
                Set.of("agent-user"), Set.of());
        ToolDefinition tool = tool(Set.of("agent-admin"), Set.of(),
                Sensitivity.NORMAL);

        assertThat(policy.decide(caller, tool).decision())
                .isEqualTo(PolicyEngine.Decision.DENY);
        assertThat(policy.isVisibleTo(caller, tool)).isFalse();
    }

    @Test
    void deniesByDefaultWhenToolDeclaresNoRequirements() {
        CallerIdentity caller = new CallerIdentity("alice",
                Set.of("agent-admin"), Set.of("tools:echo"));
        ToolDefinition tool = tool(Set.of(), Set.of(), Sensitivity.NORMAL);

        assertThat(policy.decide(caller, tool).decision())
                .isEqualTo(PolicyEngine.Decision.DENY);
    }

    @Test
    void sensitiveToolRequiresApprovalEvenForAuthorisedCaller() {
        CallerIdentity caller = new CallerIdentity("admin-agent",
                Set.of("agent-admin"), Set.of());
        ToolDefinition tool = tool(Set.of("agent-admin"), Set.of(),
                Sensitivity.SENSITIVE);

        assertThat(policy.decide(caller, tool).decision())
                .isEqualTo(PolicyEngine.Decision.APPROVAL_REQUIRED);
        // Still visible in tools/list so the agent knows it exists.
        assertThat(policy.isVisibleTo(caller, tool)).isTrue();
    }

    @Test
    void sensitiveToolStillDeniedForUnauthorisedCaller() {
        CallerIdentity caller = new CallerIdentity("mallory",
                Set.of("agent-user"), Set.of());
        ToolDefinition tool = tool(Set.of("agent-admin"), Set.of(),
                Sensitivity.SENSITIVE);

        assertThat(policy.decide(caller, tool).decision())
                .isEqualTo(PolicyEngine.Decision.DENY);
    }
}
