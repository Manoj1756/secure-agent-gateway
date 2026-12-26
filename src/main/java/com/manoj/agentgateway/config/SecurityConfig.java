package com.manoj.agentgateway.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Two mutually exclusive modes:
 *
 * <ul>
 *   <li><b>Production (default):</b> OAuth2 resource server. Every request
 *       needs a valid JWT from the configured issuer (Keycloak). Roles are
 *       read from the {@code realm_access.roles} claim and scopes from the
 *       standard {@code scope} claim.</li>
 *   <li><b>Demo ({@code gateway.demo-mode=true}):</b> no JWT validation;
 *       identity comes from X-Demo-* headers so the gateway can be tried
 *       with curl. Local development only — never enable in production.</li>
 * </ul>
 */
@Configuration
public class SecurityConfig {

    @Bean
    @ConditionalOnProperty(name = "gateway.demo-mode", havingValue = "true")
    public SecurityFilterChain demoFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "gateway.demo-mode", havingValue = "false",
            matchIfMissing = true)
    public SecurityFilterChain jwtFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/info").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter())))
                .httpBasic(httpBasic -> httpBasic.disable())
                .formLogin(form -> form.disable())
                .build();
    }

    /**
     * Map Keycloak realm roles to ROLE_* authorities and keep the default
     * SCOPE_* mapping for the scope claim. CallerIdentityResolver reads the
     * claims directly, but authorities keep standard Spring checks usable.
     */
    private JwtAuthenticationConverter jwtConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            var authorities = new java.util.ArrayList<>(
                    new org.springframework.security.oauth2.server.resource.authentication
                            .JwtGrantedAuthoritiesConverter().convert(jwt));
            Object realmAccess = jwt.getClaim("realm_access");
            if (realmAccess instanceof java.util.Map<?, ?> map
                    && map.get("roles") instanceof java.util.Collection<?> roles) {
                roles.forEach(role -> authorities.add(
                        new org.springframework.security.core.authority
                                .SimpleGrantedAuthority("ROLE_" + role)));
            }
            return authorities;
        });
        return converter;
    }
}
