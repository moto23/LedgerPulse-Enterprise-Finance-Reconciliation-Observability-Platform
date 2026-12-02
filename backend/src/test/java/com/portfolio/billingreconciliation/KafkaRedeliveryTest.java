package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

import com.portfolio.billingreconciliation.events.InvestigationActivity;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(properties={"app.security.private-training=true", "app.events.enabled=true", "app.events.poll-ms=100",
        "app.events.topic=ledgerpulse.redelivery", "app.events.group=redelivery-test"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext
@EmbeddedKafka(kraft=true, partitions=1, topics="ledgerpulse.redelivery")
@EnabledIfSystemProperty(named="kafka.replay", matches="true")
class KafkaRedeliveryTest extends ResolutionFixture {
    @SpyBean InvestigationActivity activity;
    @Autowired EmbeddedKafkaBroker broker;
    @Autowired MeterRegistry metrics;

    @Test
    void committedEffectSurvivesListenerFailureBeforeOffsetCommit() throws Exception {
        var calls = new AtomicInteger();
        var redelivered = new CountDownLatch(1);
        doAnswer(invocation -> {
            invocation.callRealMethod(); // includes the receipt/effect database commit
            if (calls.incrementAndGet() == 1) throw new IllegalStateException("Injected listener interruption after commit");
            redelivered.countDown();
            return null;
        }).when(activity).consume(anyString(), anyString());

        var event = executeRefundCorrection();
        assertThat(redelivered.await(30, TimeUnit.SECONDS)).isTrue();
        var partition = new TopicPartition("ledgerpulse.redelivery", 0);
        try (var admin = Admin.create(Map.of("bootstrap.servers", broker.getBrokersAsString()))) {
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (true) {
                var offset = admin.listConsumerGroupOffsets("redelivery-test").partitionsToOffsetAndMetadata()
                        .get(5, TimeUnit.SECONDS).get(partition);
                if (offset != null && offset.offset() == 1) break;
                assertThat(System.nanoTime()).as("offset commit deadline").isLessThan(deadline);
                Thread.sleep(50);
            }
        }
        assertThat(calls.get()).isEqualTo(2);
        assertThat(metrics.get("ledgerpulse.events.duplicates").counter().count()).isEqualTo(1);
        try (var scope = WorkspaceContext.open(event.workspace())) {
            assertThat(activity.list(event.correlationId(), 0, 10)).hasSize(1);
            assertThat(db.queryForObject("select count(*) from resolution_reversals where request_id=?",
                    Integer.class, event.aggregateId())).isOne();
        }
    }
}
