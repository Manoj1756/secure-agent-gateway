package com.manoj.agentgateway.web;

import com.manoj.agentgateway.config.GatewayProperties;
import com.manoj.agentgateway.model.CallerIdentity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Resolves the calling identity for a request.
 *
 * <p>Production: from the validated JWT — subject, Keycloak
 * {@code realm_access.roles}, and the {@code scope} claim.
 *
 * <p>Demo mode only: from {@code X-Demo-User}, {@code X-Demo-Roles} and
 * {@code X-Demo-Scopes} headers (comma-separated). This exists so the
 * gateway can be exercised with curl before Keycloak is wired up.
 * Anyone can set these headers, so demo mode must never run in production.
 */
@Component
public class CallerIdentityResolver {

    private final boolean demoMode;

    public CallerIdentityResolver(GatewayProperties properties) {
        this.demoMode = properties.demoMode();
    }

    public CallerIdentity resolve(HttpServletRequest request) {
        if (demoMode) {
            return new CallerIdentity(
                    headerOrDefault(request, "X-Demo-User", "demo-user"),
                    splitHeader(request.getHeader("X-Demo-Roles")),
                    splitHeader(request.getHeader("X-Demo-Scopes")));
        }
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            return new CallerIdentity(
                    jwt.getSubject(),
                    extractRealmRoles(jwt),
                    extractScopes(jwt));
        }
        return new CallerIdentity("anonymous", Set.of(), Set.of());
    }

    private Set<String> extractRealmRoles(Jwt jwt) {
        Object realmAccess = jwt.getClaim("realm_access");
        if (realmAccess instanceof Map<?, ?> map
                && map.get("roles") instanceof Collection<?> roles) {
            return roles.stream()
                    .map(String::valueOf)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
        }
        return Set.of();
    }

    private Set<String> extractScopes(Jwt jwt) {
        String scope = jwt.getClaimAsString("scope");
        if (scope == null || scope.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(scope.split("\\s+"))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private String headerOrDefault(HttpServletRequest request, String name,
                                   String fallback) {
        String value = request.getHeader(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private Set<String> splitHeader(String value) {
        if (value == null || value.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
