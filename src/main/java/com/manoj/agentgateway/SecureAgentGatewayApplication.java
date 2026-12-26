package com.manoj.agentgateway;

import com.manoj.agentgateway.config.GatewayProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

// KafkaAutoConfiguration is excluded so that, with audit streaming
// disabled (the default), no Kafka beans exist and nothing tries to
// reach a broker. KafkaAuditConfig wires the producer explicitly,
// only when gateway.audit.kafka.enabled=true.
@SpringBootApplication(exclude = KafkaAutoConfiguration.class)
@EnableConfigurationProperties(GatewayProperties.class)
public class SecureAgentGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(SecureAgentGatewayApplication.class, args);
    }
}
