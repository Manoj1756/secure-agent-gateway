package com.manoj.agentgateway.model;

import java.util.Set;

/**
 * Who is calling the gateway: a human user, or an AI agent acting for one.
 * Roles and scopes come from the validated JWT (or, in demo mode only,
 * from X-Demo-* headers).
 */
public record CallerIdentity(String subject, Set<String> roles, Set<String> scopes) {

    public CallerIdentity {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
        scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
    }

    public boolean hasRole(String role) {
        return roles.contains(role);
    }

    public boolean hasScope(String scope) {
        return scopes.contains(scope);
    }
}
