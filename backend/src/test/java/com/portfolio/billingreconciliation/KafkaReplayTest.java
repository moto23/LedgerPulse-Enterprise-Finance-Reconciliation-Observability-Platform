package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.portfolio.billingreconciliation.events.CorrectionEvent;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.admin.Admin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(properties={"app.security.private-training=true", "app.events.enabled=true", "app.events.poll-ms=50",
        "logging.level.org.springframework.jdbc=WARN", "logging.level.org.apache.kafka=WARN"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext
@EmbeddedKafka(kraft=true, partitions=1, topics=KafkaReplayTest.TOPIC)
@EnabledIfSystemProperty(named="kafka.replay", matches="true")
class KafkaReplayTest extends ResolutionFixture {
    static final String TOPIC = "ledgerpulse.corrections.v1";
    @Autowired KafkaTemplate<String,String> kafka;
    @Autowired EmbeddedKafkaBroker broker;
    @Autowired KafkaListenerEndpointRegistry listeners;
    @Autowired MeterRegistry metrics;

    @Test
    void replayCommittedCorrectionsAcrossListenerRestart() throws Exception {
        int unique = Integer.getInteger("replay.unique", 10);
        int deliveries = Integer.getInteger("replay.deliveries", 10_000);
        assertThat(unique).isBetween(1, 1000);
        assertThat(deliveries).isBetween(unique + 1, 100_000);
        List<CorrectionEvent> originals = new ArrayList<>();
        int initialPostings = count("resolution_reversals");
        int initialEffects = count("investigation_activity");
        for (int i = 0; i < unique; i++) originals.add(executeRefundCorrection());
        await(() -> counted("processed") == unique, Duration.ofSeconds(90));
        assertThat(initialPostings + unique).isEqualTo(count("resolution_reversals"));
        for (var event : originals) {
            assertThat(call(analyst, get("/api/cases/" + event.correlationId() + "/activity"), 200)
                    .get(0).get("eventId").asText()).isEqualTo(event.eventId().toString());
        }
        CountDownLatch stopped = new CountDownLatch(1);
        listeners.stop(stopped::countDown);
        assertThat(stopped.await(30, TimeUnit.SECONDS)).isTrue();
        listeners.start();
        long start = System.nanoTime();
        List<CompletableFuture<?>> batch = new ArrayList<>();
        for (int i = unique; i < deliveries; i++) {
            var event = originals.get(i % unique);
            batch.add(kafka.send(TOPIC, event.key(), json.writeValueAsString(event)));
            if (batch.size() == 250 || i + 1 == deliveries) {
                CompletableFuture.allOf(batch.toArray(CompletableFuture<?>[]::new)).get(20, TimeUnit.SECONDS);
                batch.clear();
            }
        }
        await(() -> counted("duplicates") == deliveries - unique, Duration.ofMinutes(5));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        // One separate poison record must be durably quarantined before its offset advances.
        var poison = kafka.send(TOPIC, "invalid", "{}").get(10, TimeUnit.SECONDS).getRecordMetadata();
        try (var admin = Admin.create(Map.of("bootstrap.servers", broker.getBrokersAsString()))) {
            await(() -> {
                try {
                    var offsets = admin.listConsumerGroupOffsets("investigation-activity-v1")
                            .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS);
                    return offsets.values().stream().mapToLong(o -> o.offset()).sum() == deliveries + 1L;
                } catch (Exception e) { throw new IllegalStateException(e); }
            }, Duration.ofSeconds(30));
        }
        int quarantined = db.queryForObject("""
                select count(*) from public.correction_event_quarantine where topic=? and partition_id=? and record_offset=?
                """, Integer.class, TOPIC, poison.partition(), poison.offset());
        assertThat(quarantined).isOne();
        int effects = count("investigation_activity") - initialEffects;
        int postings = count("resolution_reversals") - initialPostings;
        assertThat(effects).isEqualTo(unique);
        assertThat(postings).isEqualTo(unique);
        assertThat(counted("published")).isEqualTo(unique);
        System.out.printf("KAFKA_REPLAY unique=%d validDeliveries=%d duplicates=%d effects=%d financialPostings=%d replayPostings=0 poison=%d replayMs=%d%n",
                unique, deliveries, (int) counted("duplicates"), effects, postings, quarantined, elapsedMs);
    }

    private double counted(String suffix) { return metrics.get("ledgerpulse.events." + suffix).counter().count(); }

    private int count(String table) {
        try (var ignored = WorkspaceContext.open(WorkspaceContext.TRAINING)) {
            return db.queryForObject("select count(*) from " + table, Integer.class);
        }
    }

    private static void await(BooleanSupplier ready, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!ready.getAsBoolean()) {
            if (System.nanoTime() >= deadline) throw new AssertionError("Replay deadline reached");
            Thread.sleep(100);
        }
    }
}
