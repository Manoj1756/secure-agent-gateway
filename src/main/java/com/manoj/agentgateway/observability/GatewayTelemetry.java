package com.manoj.agentgateway.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Single seam for gateway observability: Micrometer Observations
 * (exported as OpenTelemetry spans via the OTLP exporter) and
 * Micrometer metrics (exposed at {@code /actuator/prometheus} and
 * {@code /actuator/metrics}).
 *
 * <p>Span names are stable and low-cardinality:
 * {@code mcp.tools.list}, {@code mcp.tools.call}, and child spans
 * {@code gateway.rate_limit.check}, {@code gateway.policy.decision},
 * {@code gateway.approval.create}, {@code gateway.tool.execute},
 * {@code gateway.audit.publish}, {@code gateway.approval.approve},
 * {@code gateway.approval.reject}. A span started while another
 * observation scope is open automatically becomes its child, and the
 * whole tree hangs under Spring Boot's HTTP server span, which honours
 * inbound W3C {@code traceparent} headers.
 *
 * <p>Privacy/cardinality rules, mirroring the audit log:
 * <ul>
 *   <li>Argument values and tokens are never tagged on spans or
 *       metrics.</li>
 *   <li>Caller id appears only as a high-cardinality span tag (it is
 *       already in the audit log); it is never a metric tag.</li>
 *   <li>Metric tags are only {@code tool} and {@code decision}/
 *       {@code outcome}, both bounded sets. Unknown tool names supplied
 *       by callers are bucketed as {@code unknown} in metrics so a
 *       caller cannot inflate metric cardinality.</li>
 *   <li>A policy denial or rate-limit rejection is a normal outcome,
 *       recorded as the {@code gateway.decision} tag — not a span
 *       error. Span error status is reserved for execution/system
 *       failures, so error-rate alerts stay meaningful.</li>
 * </ul>
 */
@Component
public class GatewayTelemetry {

    private final ObservationRegistry observationRegistry;
    private final MeterRegistry meterRegistry;
    private final Tracer tracer;

    @Autowired
    public GatewayTelemetry(ObservationRegistry observationRegistry,
                            MeterRegistry meterRegistry,
                            ObjectProvider<Tracer> tracerProvider) {
        this(observationRegistry, meterRegistry,
                tracerProvider.getIfAvailable(() -> Tracer.NOOP));
    }

    /** Direct wiring for tests/manual use. */
    public GatewayTelemetry(ObservationRegistry observationRegistry,
                            MeterRegistry meterRegistry,
                            Tracer tracer) {
        this.observationRegistry = observationRegistry;
        this.meterRegistry = meterRegistry;
        this.tracer = tracer;
    }

    /**
     * Create a span observation, not yet started. Tag it first, then
     * {@code start()} it: tags added to an Observation after start are
     * not guaranteed to reach the exported span.
     */
    public Observation newSpan(String name) {
        return Observation.createNotStarted(name, observationRegistry);
    }

    /**
     * Tag the currently scoped span directly. For values only known
     * after the span started (decision, sensitivity, outcome), where
     * Observation key-values added late may miss the exported span.
     */
    public void tagCurrentSpan(String key, String value) {
        Span span = tracer.currentSpan();
        if (span != null && value != null) {
            span.tag(key, value);
        }
    }

    /** One tools/call outcome, plus its end-to-end duration. */
    public void recordToolCall(String tool, String decision,
                               long durationMillis) {
        meterRegistry.counter("gateway.tool.calls",
                        "tool", tool, "decision", decision)
                .increment();
        meterRegistry.timer("gateway.tool.call.duration",
                        "tool", tool, "decision", decision)
                .record(durationMillis, TimeUnit.MILLISECONDS);
    }

    public void recordRateLimitRejection(String tool) {
        meterRegistry.counter("gateway.rate.limit.rejections",
                        "tool", tool)
                .increment();
    }

    /** outcome: requested | approved | rejected | conflict | forbidden */
    public void recordApprovalOutcome(String outcome, String tool) {
        meterRegistry.counter("gateway.approvals",
                        "outcome", outcome, "tool", tool)
                .increment();
    }

    public void recordToolsList(int visibleTools) {
        meterRegistry.counter("gateway.tools.list").increment();
        meterRegistry.summary("gateway.tools.visible")
                .record(visibleTools);
    }
}
