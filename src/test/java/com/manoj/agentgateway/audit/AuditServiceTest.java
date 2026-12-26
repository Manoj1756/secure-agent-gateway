package com.manoj.agentgateway.audit;

import com.manoj.agentgateway.config.GatewayProperties;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AuditServiceTest {

    private GatewayProperties properties() {
        return new GatewayProperties(true,
                new GatewayProperties.RateLimit(30, 60),
                new GatewayProperties.Audit(500),
                new GatewayProperties.Approval(15));
    }

    @Test
    void recordsLocallyAndPublishesSameEntry() {
        List<AuditService.AuditEntry> published = new ArrayList<>();
        AuditService service =
                new AuditService(properties(), List.of(published::add));

        service.record("alice", "tools/call", "ping", "ALLOW", "ok",
                Map.of("recordId", "42"), 3L);

        assertThat(service.recent(10)).hasSize(1);
        assertThat(published).hasSize(1);
        AuditService.AuditEntry entry = published.get(0);
        assertThat(entry).isEqualTo(service.recent(10).get(0));
        assertThat(entry.eventId()).isNotNull();
        // Hash only, never the argument value.
        assertThat(entry.argumentsHash()).hasSize(64); // SHA-256 hex
        // No span active in this unit test: trace ids are null, and
        // recording still works (see GatewayObservabilityTest for the
        // correlated case).
        assertThat(entry.traceId()).isNull();
        assertThat(entry.spanId()).isNull();
    }

    @Test
    void localOnlyWhenNoPublishersConfigured() {
        AuditService service = new AuditService(properties());

        service.record("alice", "tools/list", null, "ALLOW", "ok",
                Map.of(), 1L);

        assertThat(service.recent(10)).hasSize(1);
        assertThat(service.recent(10).get(0).caller()).isEqualTo("alice");
    }
}
