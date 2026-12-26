package com.manoj.agentgateway.observability;

import com.manoj.agentgateway.audit.AuditService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tracing/metrics end-to-end in demo mode. Sampling is forced to 1.0
 * (test application.yml defaults it to 0) and an in-memory
 * {@link SpanExporter} replaces the OTLP exporter, so no collector is
 * needed. Spans arrive via Boot's BatchSpanProcessor, hence the
 * polling assertions.
 */
@SpringBootTest(properties = "management.tracing.sampling.probability=1.0")
@AutoConfigureMockMvc
// Nested @TestConfiguration below is auto-detected by @SpringBootTest.
class GatewayObservabilityTest {

    /** Collects exported spans instead of sending them over OTLP. */
    static class CollectingSpanExporter implements SpanExporter {
        final List<SpanData> spans = new CopyOnWriteArrayList<>();

        @Override
        public CompletableResultCode export(Collection<SpanData> batch) {
            spans.addAll(batch);
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
        }

        List<SpanData> named(String name, String callerId) {
            return spans.stream()
                    .filter(span -> span.getName().equals(name))
                    .filter(span -> callerId.equals(span.getAttributes()
                            .get(io.opentelemetry.api.common.AttributeKey
                                    .stringKey("caller.id"))))
                    .toList();
        }
    }

    @TestConfiguration
    static class InMemoryExporterConfig {
        @Bean
        CollectingSpanExporter collectingSpanExporter() {
            return new CollectingSpanExporter();
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CollectingSpanExporter exporter;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private AuditService auditService;

    private double toolCallCount(String tool, String decision) {
        Counter counter = meterRegistry.find("gateway.tool.calls")
                .tags("tool", tool, "decision", decision)
                .counter();
        return counter == null ? 0.0 : counter.count();
    }

    @Test
    void allowedCallProducesSpanTreeMetricAndCorrelatedAudit()
            throws Exception {
        double before = toolCallCount("ping", "ALLOW");

        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Demo-User", "alice-obs")
                        .header("X-Demo-Roles", "agent-user")
                        .content("""
                                {"jsonrpc":"2.0","id":1,"method":"tools/call",
                                 "params":{"name":"ping","arguments":{}}}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.status").value("ok"));

        // Metric increments immediately, no batching involved.
        assertThat(toolCallCount("ping", "ALLOW")).isEqualTo(before + 1);

        await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(() -> {
            List<SpanData> calls =
                    exporter.named("mcp.tools.call", "alice-obs");
            assertThat(calls).hasSize(1);
            SpanData call = calls.get(0);
            assertThat(call.getAttributes().get(
                    io.opentelemetry.api.common.AttributeKey
                            .stringKey("gateway.decision")))
                    .isEqualTo("ALLOW");
            assertThat(call.getAttributes().get(
                    io.opentelemetry.api.common.AttributeKey
                            .stringKey("tool.name")))
                    .isEqualTo("ping");

            // Child spans share the trace and parent to the call span.
            List<SpanData> children = exporter.spans.stream()
                    .filter(span -> span.getTraceId()
                            .equals(call.getTraceId()))
                    .filter(span -> span.getParentSpanId()
                            .equals(call.getSpanId()))
                    .toList();
            assertThat(children).extracting(SpanData::getName)
                    .contains("gateway.rate_limit.check",
                            "gateway.policy.decision",
                            "gateway.tool.execute");
        });

        // Audit entry correlates with the trace.
        SpanData call = exporter.named("mcp.tools.call", "alice-obs").get(0);
        AuditService.AuditEntry entry = auditService.recent(50).stream()
                .filter(e -> e.caller().equals("alice-obs"))
                .findFirst().orElseThrow();
        assertThat(entry.traceId()).isEqualTo(call.getTraceId());
        assertThat(entry.spanId()).isEqualTo(call.getSpanId());
    }

    @Test
    void deniedCallIsTaggedOutcomeNotSpanError() throws Exception {
        double before = toolCallCount("delete_record", "DENY");

        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Demo-User", "mallory-obs")
                        .header("X-Demo-Roles", "agent-user")
                        .content("""
                                {"jsonrpc":"2.0","id":2,"method":"tools/call",
                                 "params":{"name":"delete_record",
                                           "arguments":{"recordId":"42"}}}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.error.data.decision").value("DENY"));

        assertThat(toolCallCount("delete_record", "DENY"))
                .isEqualTo(before + 1);

        await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(() -> {
            List<SpanData> calls =
                    exporter.named("mcp.tools.call", "mallory-obs");
            assertThat(calls).hasSize(1);
            SpanData call = calls.get(0);
            assertThat(call.getAttributes().get(
                    io.opentelemetry.api.common.AttributeKey
                            .stringKey("gateway.decision")))
                    .isEqualTo("DENY");
            // Denial is an expected outcome, not a span error.
            assertThat(call.getStatus().getStatusCode())
                    .isNotEqualTo(
                            io.opentelemetry.api.trace.StatusCode.ERROR);
            // Tool never executed.
            assertThat(exporter.spans.stream()
                    .filter(span -> span.getTraceId()
                            .equals(call.getTraceId()))
                    .map(SpanData::getName))
                    .doesNotContain("gateway.tool.execute");
        });
    }
}
