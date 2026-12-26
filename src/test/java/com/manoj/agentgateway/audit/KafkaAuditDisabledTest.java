package com.manoj.agentgateway.audit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.kafka.core.KafkaTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * With gateway.audit.kafka.enabled=false (test application.yml, the
 * default), there must be no audit publisher and no Kafka beans at
 * all — demo mode and tests run without a broker.
 */
@SpringBootTest
class KafkaAuditDisabledTest {

    @Autowired
    private ApplicationContext context;

    @Test
    void noKafkaBeansWhenStreamingDisabled() {
        assertThat(context.getBeansOfType(AuditPublisher.class)).isEmpty();
        assertThat(context.getBeansOfType(KafkaTemplate.class)).isEmpty();
    }
}
