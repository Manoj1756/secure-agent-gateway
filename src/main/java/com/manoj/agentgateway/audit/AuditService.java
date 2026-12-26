package com.manoj.agentgateway.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.manoj.agentgateway.config.GatewayProperties;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Append-only audit trail of every gateway decision.
 *
 * <p>Argument <em>values</em> are never stored — only a SHA-256 hash of
 * their canonical JSON — so the log proves what was decided without
 * leaking tool inputs.
 *
 * <p>Entries are kept in an in-memory ring buffer (served by
 * {@code GET /audit}) and then handed to any {@link AuditPublisher}
 * beans — e.g. Kafka streaming when
 * {@code gateway.audit.kafka.enabled=true}. With no publishers (the
 * default) behaviour is purely local, exactly as before.
 *
 * <p>Each entry also carries the active trace/span ids (when a span is
 * in scope at record time), so an audit entry — local or streamed to
 * Kafka — can be correlated with its trace in Jaeger and with the
 * {@code [traceId,spanId]} correlation ids in the application log.
 * Both are {@code null} when no span is active.
 */
@Service
public class AuditService {

    public record AuditEntry(
            UUID eventId,
            Instant timestamp,
            String caller,
            String method,
            String tool,
            String decision,
            String detail,
            String argumentsHash,
            long latencyMillis,
            String traceId,
            String spanId) {

        /** Pre-tracing constructor; trace ids unknown. */
        public AuditEntry(UUID eventId, Instant timestamp, String caller,
                          String method, String tool, String decision,
                          String detail, String argumentsHash,
                          long latencyMillis) {
            this(eventId, timestamp, caller, method, tool, decision,
                    detail, argumentsHash, latencyMillis, null, null);
        }
    }

    private final int maxEntries;
    private final List<AuditPublisher> publishers;
    private final ObservationRegistry observationRegistry;
    private final Tracer tracer;
    private final Deque<AuditEntry> entries = new ArrayDeque<>();
    private final ObjectMapper canonicalMapper = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    @Autowired
    public AuditService(GatewayProperties properties,
                        List<AuditPublisher> publishers,
                        ObservationRegistry observationRegistry,
                        ObjectProvider<Tracer> tracerProvider) {
        // Tracing may be disabled by configuration; audit must work
        // regardless, just without trace correlation.
        this(properties, publishers, observationRegistry,
                tracerProvider.getIfAvailable(() -> Tracer.NOOP));
    }

    private AuditService(GatewayProperties properties,
                         List<AuditPublisher> publishers,
                         ObservationRegistry observationRegistry,
                         Tracer tracer) {
        this.maxEntries = properties.audit().maxEntries();
        this.publishers = List.copyOf(publishers);
        this.observationRegistry = observationRegistry;
        this.tracer = tracer;
    }

    /** No streaming publishers. Used by tests/manual wiring. */
    public AuditService(GatewayProperties properties,
                        List<AuditPublisher> publishers) {
        this(properties, publishers, ObservationRegistry.create(),
                Tracer.NOOP);
    }

    /** Local-only audit, no streaming. Used by tests/manual wiring. */
    public AuditService(GatewayProperties properties) {
        this(properties, List.of());
    }

    public void record(String caller, String method, String tool,
                       String decision, String detail,
                       Map<String, Object> arguments,
                       long latencyMillis) {
        Span currentSpan = tracer.currentSpan();
        AuditEntry entry = new AuditEntry(
                UUID.randomUUID(), Instant.now(), caller, method, tool,
                decision, detail, hashArguments(arguments), latencyMillis,
                currentSpan != null ? currentSpan.context().traceId() : null,
                currentSpan != null ? currentSpan.context().spanId() : null);
        synchronized (entries) {
            entries.addLast(entry);
            while (entries.size() > maxEntries) {
                entries.removeFirst();
            }
        }
        if (publishers.isEmpty()) {
            return;
        }
        // Publish outside the lock, after the local record is safe,
        // under its own child span so slow/failing publishers are
        // visible in the trace. Publishers decide their own failure
        // behaviour: the Kafka publisher logs and swallows by default,
        // and only throws in strict (fail-on-error) mode.
        Observation observation = Observation
                .createNotStarted("gateway.audit.publish",
                        observationRegistry)
                .lowCardinalityKeyValue("gateway.decision", decision)
                .start();
        try (Observation.Scope scope = observation.openScope()) {
            for (AuditPublisher publisher : publishers) {
                publisher.publish(entry);
            }
        } catch (RuntimeException e) {
            observation.error(e);
            throw e;
        } finally {
            observation.stop();
        }
    }

    /** Most recent entries first. */
    public List<AuditEntry> recent(int limit) {
        List<AuditEntry> snapshot;
        synchronized (entries) {
            snapshot = List.copyOf(entries);
        }
        return snapshot.stream()
                .sorted((a, b) -> b.timestamp().compareTo(a.timestamp()))
                .limit(Math.max(0, limit))
                .toList();
    }

    String hashArguments(Map<String, Object> arguments) {
        if (arguments == null || arguments.isEmpty()) {
            return null;
        }
        try {
            String canonical = canonicalMapper.writeValueAsString(arguments);
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            // Auditing must never break the request path.
            return "unhashable";
        }
    }
}
