package com.manoj.agentgateway.web;

import com.manoj.agentgateway.audit.AuditService;
import com.manoj.agentgateway.model.CallerIdentity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Read-only view of the audit trail. Requires the {@code approver} or
 * {@code auditor} role. Entries never contain argument values, only
 * their SHA-256 hash.
 */
@RestController
@RequestMapping("/audit")
public class AuditController {

    private final AuditService auditService;
    private final CallerIdentityResolver identityResolver;

    public AuditController(AuditService auditService,
                           CallerIdentityResolver identityResolver) {
        this.auditService = auditService;
        this.identityResolver = identityResolver;
    }

    @GetMapping
    public ResponseEntity<?> recent(
            @RequestParam(defaultValue = "50") int limit,
            HttpServletRequest request) {
        CallerIdentity caller = identityResolver.resolve(request);
        if (!caller.hasRole("approver") && !caller.hasRole("auditor")) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "The approver or auditor role is required"));
        }
        int boundedLimit = Math.min(Math.max(limit, 1), 500);
        return ResponseEntity.ok(Map.of(
                "entries", auditService.recent(boundedLimit)));
    }
}
