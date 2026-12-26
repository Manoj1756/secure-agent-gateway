package com.manoj.agentgateway.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests with a mocked KafkaTemplate: they verify topic, key,
 * JSON payload and failure behaviour without needing a broker. Real
 * delivery is exercised via docker compose (see README).
 */
class KafkaAuditPublisherTest {

    private KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        kafkaTemplate = mock(KafkaTemplate.class);
    }

    private KafkaAuditPublisher publisher(boolean failOnError) {
        return new KafkaAuditPublisher(kafkaTemplate, objectMapper,
                "gateway.audit.events", failOnError);
    }

    private AuditService.AuditEntry entry() {
        return new AuditService.AuditEntry(
                UUID.randomUUID(), Instant.parse("2026-12-26T05:00:00Z"),
                "alice", "tools/call", "delete_record", "DENY",
                "missing role agent-admin", "abc123hash", 7L,
                "4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7");
    }

    private void stubSuccess() {
        RecordMetadata metadata = mock(RecordMetadata.class);
        when(metadata.partition()).thenReturn(0);
        when(metadata.offset()).thenReturn(0L);
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(
                        new SendResult<>(null, metadata)));
    }

    @Test
    void publishesJsonEventKeyedByCaller() throws Exception {
        stubSuccess();
        AuditService.AuditEntry entry = entry();

        publisher(false).publish(entry);

        ArgumentCaptor<String> topic = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> payload =
                ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(
                topic.capture(), key.capture(), payload.capture());
        assertThat(topic.getValue()).isEqualTo("gateway.audit.events");
        // Keyed by caller: per-caller ordering on one partition.
        assertThat(key.getValue()).isEqualTo("alice");

        JsonNode json = objectMapper.readTree(payload.getValue());
        assertThat(json.get("eventId").asText())
                .isEqualTo(entry.eventId().toString());
        assertThat(json.get("timestamp").asText())
                .isEqualTo("2026-12-26T05:00:00Z");
        assertThat(json.get("caller").asText()).isEqualTo("alice");
        assertThat(json.get("method").asText()).isEqualTo("tools/call");
        assertThat(json.get("tool").asText()).isEqualTo("delete_record");
        assertThat(json.get("decision").asText()).isEqualTo("DENY");
        assertThat(json.get("argumentsHash").asText())
                .isEqualTo("abc123hash");
        assertThat(json.get("latencyMillis").asLong()).isEqualTo(7L);
        // Trace correlation ids ride along for audit <-> trace joins.
        assertThat(json.get("traceId").asText())
                .isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(json.get("spanId").asText())
                .isEqualTo("00f067aa0ba902b7");
        // Argument values are never published, only their hash.
        assertThat(payload.getValue()).doesNotContain("recordId");
    }

    @Test
    void asyncFailureIsSwallowedByDefault() {
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(
                        new RuntimeException("broker down")));

        assertThatCode(() -> publisher(false).publish(entry()))
                .doesNotThrowAnyException();
    }

    @Test
    void syncFailureIsSwallowedByDefault() {
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("no producer"));

        assertThatCode(() -> publisher(false).publish(entry()))
                .doesNotThrowAnyException();
    }

    @Test
    void strictModeSurfacesAsyncFailure() {
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(
                        new RuntimeException("broker down")));

        assertThatThrownBy(() -> publisher(true).publish(entry()))
                .isInstanceOf(AuditPublishException.class);
    }

    @Test
    void strictModeSurfacesSyncFailure() {
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("no producer"));

        assertThatThrownBy(() -> publisher(true).publish(entry()))
                .isInstanceOf(AuditPublishException.class);
    }

    @Test
    void strictModeSucceedsWhenBrokerAcks() {
        stubSuccess();

        assertThatCode(() -> publisher(true).publish(entry()))
                .doesNotThrowAnyException();
    }
}
