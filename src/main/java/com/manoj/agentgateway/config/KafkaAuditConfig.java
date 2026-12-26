package com.manoj.agentgateway.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.manoj.agentgateway.audit.AuditPublisher;
import com.manoj.agentgateway.audit.KafkaAuditPublisher;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;

import java.util.HashMap;
import java.util.Map;

/**
 * Kafka audit streaming beans, created only when
 * {@code gateway.audit.kafka.enabled=true}. The application excludes
 * Boot's {@code KafkaAutoConfiguration}, so with streaming disabled
 * there are no Kafka beans and no broker connection attempts at all —
 * demo mode and tests run without Kafka.
 *
 * <p>Producer settings come from {@code spring.kafka.*} in
 * application.yml (bootstrap servers, acks, retries, and the
 * {@code spring.kafka.producer.properties.*} map for idempotence and
 * timeouts).
 */
@Configuration
@ConditionalOnProperty(prefix = "gateway.audit.kafka", name = "enabled",
        havingValue = "true")
@EnableConfigurationProperties(KafkaProperties.class)
public class KafkaAuditConfig {

    @Bean
    public ProducerFactory<String, String> auditProducerFactory(
            KafkaProperties kafkaProperties) {
        Map<String, Object> config = new HashMap<>();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
                kafkaProperties.getBootstrapServers());
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG,
                StringSerializer.class);
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG,
                StringSerializer.class);
        KafkaProperties.Producer producer = kafkaProperties.getProducer();
        if (producer.getAcks() != null) {
            config.put(ProducerConfig.ACKS_CONFIG, producer.getAcks());
        }
        if (producer.getRetries() != null) {
            config.put(ProducerConfig.RETRIES_CONFIG,
                    producer.getRetries());
        }
        // Idempotence, delivery/request timeouts, linger, etc. from
        // spring.kafka.producer.properties.* in application.yml.
        config.putAll(producer.getProperties());
        return new DefaultKafkaProducerFactory<>(config);
    }

    @Bean
    public KafkaTemplate<String, String> auditKafkaTemplate(
            ProducerFactory<String, String> auditProducerFactory) {
        return new KafkaTemplate<>(auditProducerFactory);
    }

    @Bean
    public AuditPublisher kafkaAuditPublisher(
            KafkaTemplate<String, String> auditKafkaTemplate,
            ObjectMapper objectMapper,
            GatewayProperties properties) {
        return new KafkaAuditPublisher(
                auditKafkaTemplate, objectMapper, properties);
    }
}
