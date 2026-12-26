package com.manoj.agentgateway.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Metric recording with a plain in-memory registry: no Spring needed. */
class GatewayTelemetryTest {

    private final SimpleMeterRegistry meterRegistry =
            new SimpleMeterRegistry();
    private final GatewayTelemetry telemetry = new GatewayTelemetry(
            ObservationRegistry.create(), meterRegistry,
            Tracer.NOOP);

    @Test
    void recordsToolCallCounterAndTimerByToolAndDecision() {
        telemetry.recordToolCall("ping", "ALLOW", 12);
        telemetry.recordToolCall("ping", "ALLOW", 8);
        telemetry.recordToolCall("delete_record", "DENY", 3);

        assertThat(meterRegistry.get("gateway.tool.calls")
                .tags("tool", "ping", "decision", "ALLOW")
                .counter().count()).isEqualTo(2.0);
        assertThat(meterRegistry.get("gateway.tool.calls")
                .tags("tool", "delete_record", "decision", "DENY")
                .counter().count()).isEqualTo(1.0);
        assertThat(meterRegistry.get("gateway.tool.call.duration")
                .tags("tool", "ping", "decision", "ALLOW")
                .timer().count()).isEqualTo(2L);
    }

    @Test
    void recordsRateLimitAndApprovalCounters() {
        telemetry.recordRateLimitRejection("ping");
        telemetry.recordApprovalOutcome("requested", "delete_record");
        telemetry.recordApprovalOutcome("approved", "delete_record");

        assertThat(meterRegistry.get("gateway.rate.limit.rejections")
                .tag("tool", "ping").counter().count()).isEqualTo(1.0);
        assertThat(meterRegistry.get("gateway.approvals")
                .tags("outcome", "requested", "tool", "delete_record")
                .counter().count()).isEqualTo(1.0);
        assertThat(meterRegistry.get("gateway.approvals")
                .tags("outcome", "approved", "tool", "delete_record")
                .counter().count()).isEqualTo(1.0);
    }

    @Test
    void metricTagsNeverIncludeCaller() {
        telemetry.recordToolCall("ping", "ALLOW", 1);

        assertThat(meterRegistry.getMeters())
                .flatMap(meter -> meter.getId().getTags())
                .noneMatch(tag -> tag.getKey().contains("caller"));
    }
}
