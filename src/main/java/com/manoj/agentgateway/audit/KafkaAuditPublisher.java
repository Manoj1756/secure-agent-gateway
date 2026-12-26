package com.manoj.agentgateway.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.manoj.agentgateway.config.GatewayProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Streams every audit entry to Kafka as a JSON event, keyed by caller
 * so all events for one caller land on the same partition in order.
 *
 * <p>Semantics are at-least-once and best-effort: the entry is recorded
 * locally first, then sent asynchronously. A crash between the local
 * record and the broker ack can lose the streamed copy, and producer
 * retries can duplicate it (consumers should deduplicate on
 * {@code eventId}). A hard audit guarantee would need a transactional
 * outbox; see the README.
 *
 * <p>By default a publish failure is logged at ERROR and swallowed —
 * auditing must not break tool calls. With
 * {@code gateway.audit.kafka.fail-on-error=true} the send is awaited
 * (up to {@value #STRICT_WAIT_SECONDS}s) and failures surface as
 * {@link AuditPublishException}; note the tool call itself has usually
 * already executed by audit time, so strict mode trades response
 * success for visibility, it cannot un-execute anything.
 *
 * <p>Argument values are never published, only their SHA-256 hash —
 * the same privacy rule as the local audit log.
 */
public class KafkaAuditPublisher implements AuditPublisher {

    private static final Logger log =
            LoggerFactory.getLogger(KafkaAuditPublisher.class);

    static final long STRICT_WAIT_SECONDS = 10;

    /** Wire format of one audit event on the Kafka topic. */
    public record AuditEvent(
            UUID eventId,
            Instant timestamp,
            String caller,
            String method,
            String tool,
            String decision,
            String detail,
            String argumentsHash,
            long latencyMillis,
            // Trace correlation ids, null when no span was active.
            // Added after latencyMillis so existing consumers keep
            // working: new JSON fields only, nothing renamed/removed.
            String traceId,
            String spanId) {

        static AuditEvent from(AuditService.AuditEntry entry) {
            return new AuditEvent(entry.eventId(), entry.timestamp(),
                    entry.caller(), entry.method(), entry.tool(),
                    entry.decision(), entry.detail(),
                    entry.argumentsHash(), entry.latencyMillis(),
                    entry.traceId(), entry.spanId());
        }
    }

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final String topic;
    private final boolean failOnError;

    public KafkaAuditPublisher(KafkaTemplate<String, String> kafkaTemplate,
                               ObjectMapper objectMapper,
                               GatewayProperties properties) {
        this(kafkaTemplate, objectMapper,
                properties.audit().kafka().topic(),
                properties.audit().kafka().failOnError());
    }

    KafkaAuditPublisher(KafkaTemplate<String, String> kafkaTemplate,
                        ObjectMapper objectMapper,
                        String topic, boolean failOnError) {
        this.kafkaTemplate = kafkaTemplate;
        // Own copy so Instant serialises as ISO-8601 regardless of how
        // the application mapper is configured.
        this.objectMapper = objectMapper.copy()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        this.topic = topic;
        this.failOnError = failOnError;
    }

    @Override
    public void publish(AuditService.AuditEntry entry) {
        String key = (entry.caller() == null || entry.caller().isBlank())
                ? "unknown" : entry.caller();
        String payload;
        try {
            payload = objectMapper.writeValueAsString(
                    AuditEvent.from(entry));
        } catch (JsonProcessingException e) {
            handleFailure(entry, "serialise audit event", e);
            return;
        }

        CompletableFuture<SendResult<String, String>> future;
        try {
            future = kafkaTemplate.send(topic, key, payload);
        } catch (RuntimeException e) {
            // e.g. producer cannot be created / metadata unavailable.
            handleFailure(entry, "send audit event", e);
            return;
        }

        future.whenComplete((result, error) -> {
            if (error != null) {
                log.error("Failed to publish audit event {} (caller={}, "
                                + "tool={}, decision={}) to Kafka topic {}",
                        entry.eventId(), entry.caller(), entry.tool(),
                        entry.decision(), topic, error);
            } else if (log.isDebugEnabled()) {
                log.debug("Published audit event {} to {} partition {} "
                                + "offset {}",
                        entry.eventId(), topic,
                        result.getRecordMetadata().partition(),
                        result.getRecordMetadata().offset());
            }
        });

        if (failOnError) {
            try {
                future.get(STRICT_WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AuditPublishException(
                        "Interrupted publishing audit event "
                                + entry.eventId() + " to " + topic, e);
            } catch (ExecutionException | TimeoutException e) {
                throw new AuditPublishException(
                        "Failed to publish audit event " + entry.eventId()
                                + " to " + topic, e);
            }
        }
    }

    private void handleFailure(AuditService.AuditEntry entry,
                               String action, Exception e) {
        if (failOnError) {
            throw new AuditPublishException(
                    "Failed to " + action + " " + entry.eventId()
                            + " for topic " + topic, e);
        }
        log.error("Failed to {} {} (caller={}, tool={}, decision={}) "
                        + "for Kafka topic {}; tool call unaffected, "
                        + "local audit entry retained",
                action, entry.eventId(), entry.caller(), entry.tool(),
                entry.decision(), topic, e);
    }
}
