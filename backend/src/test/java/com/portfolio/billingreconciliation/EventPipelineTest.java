package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.portfolio.billingreconciliation.events.*;
import com.portfolio.billingreconciliation.workspace.*;

import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.kafka.core.KafkaTemplate;

import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.*;

@SpringBootTest(properties={"app.security.private-training=true", "app.security.demo-capacity=8"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext
class EventPipelineTest extends ResolutionFixture {
    @Autowired OutboxPublisher publisher;
    @Autowired InvestigationActivity activity;
    @MockBean KafkaTemplate<String,String> kafka;

    @Test
    void transientFailureBacksOffAndFifthFailureParksTheEvent() throws Exception {
        var event = executeRefundCorrection();
        try (var scope = WorkspaceContext.open(event.workspace())) {
            when(kafka.send(anyString(), anyString(), anyString())).thenReturn(
                    CompletableFuture.failedFuture(new IllegalStateException("Injected broker failure")));
            for (int i = 1; i <= 5; i++) {
                assertThat(publisher.publishNext()).isTrue();
                assertThat(db.queryForObject("select failures from correction_outbox where event_id=?", Integer.class,
                        event.eventId())).isEqualTo(i);
                assertThat(publisher.publishNext()).isFalse();
                db.update("update correction_outbox set next_attempt_at=current_timestamp where event_id=?", event.eventId());
            }
            assertThat(status(event)).isEqualTo("FAILED");
            assertThat(publisher.publishNext()).isFalse();
        }
    }

    @Test
    void claimSurvivesCompetingPublisherAndAcknowledgedSendCanBeRepeated() throws Exception {
        var event = executeRefundCorrection();
        String wire = json.writeValueAsString(event);
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        when(kafka.send(anyString(), eq(event.key()), eq(wire))).thenAnswer(call -> {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) { throw new IllegalStateException("Lost DB commit"); }
            });
            entered.countDown();
            assertThat(finish.await(10, TimeUnit.SECONDS)).isTrue();
            return CompletableFuture.completedFuture(null);
        }).thenReturn(CompletableFuture.completedFuture(null));
        try (var pool = Executors.newSingleThreadExecutor(); var scope = WorkspaceContext.open(event.workspace())) {
            var first = pool.submit(() -> {
                try (var worker = WorkspaceContext.open(event.workspace())) { return publisher.publishNext(); }
            });
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(publisher.publishNext()).isFalse();
            } finally { finish.countDown(); }
            assertThatThrownBy(() -> first.get(10, TimeUnit.SECONDS)).hasRootCauseMessage("Lost DB commit");
            assertThat(status(event)).isEqualTo("PENDING");
            assertThat(publisher.publishNext()).isTrue();
            assertThat(status(event)).isEqualTo("PUBLISHED");
            verify(kafka,times(2)).send(anyString(), eq(event.key()), eq(wire));
        }
    }

    @Test
    void consumerRollbackRedeliveryAndForeignReferenceValidation() throws Exception {
        var event = executeRefundCorrection();
        String wire = json.writeValueAsString(event);
        try (var scope = WorkspaceContext.open(event.workspace())) {
            db.execute("alter table investigation_activity add constraint inject_activity_failure check (event_id <> '"
                    + event.eventId() + "')");
            try {
                assertThatThrownBy(() -> activity.consume(event.key(), wire)).isInstanceOf(RuntimeException.class);
                assertThat(activity.list(event.correlationId(),0,20)).isEmpty();
            } finally { db.execute("alter table investigation_activity drop constraint inject_activity_failure"); }
        }
        assertThatThrownBy(() -> activity.consume("wrong-key", wire)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> activity.consume(event.key(), wire.replace("\"schemaVersion\":1", "\"schemaVersion\":2")))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> activity.consume(event.key(), wire.replace("REVERSE_DUPLICATE_REFUND", "other")))
                .isInstanceOf(RuntimeException.class);
        var session = csrf(mvc, new MockHttpSession());
        var demo = call(session, post("/api/auth/demo"), 201);
        String foreign = demo.get("workspaceId").asText();
        String otherWire = wire.replace(event.workspace(), foreign);
        String otherKey = event.key().replace(event.workspace(), foreign);
        assertThatThrownBy(() -> activity.consume(otherKey, otherWire)).isInstanceOf(RuntimeException.class);
        call(csrf(mvc,session.session()), get("/api/cases/" + event.correlationId() + "/activity"),404);
        db.update("update public.workspace_catalog set expires_at=current_timestamp where schema_name=?", foreign);
        assertThatThrownBy(() -> activity.consume(otherKey, otherWire)).isInstanceOf(RuntimeException.class);
        try (var scope = WorkspaceContext.open(foreign)) {
            assertThat(db.queryForObject("select count(*) from investigation_activity", Integer.class)).isZero();
        }
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            Callable<Void> replay = () -> { start.await(); activity.consume(event.key(),wire); return null; };
            var left = pool.submit(replay);
            var right = pool.submit(replay);
            start.countDown();
            left.get(10,TimeUnit.SECONDS);
            right.get(10,TimeUnit.SECONDS);
        }
        try (var scope = WorkspaceContext.open(event.workspace())) {
            assertThat(activity.list(event.correlationId(),0,20)).singleElement()
                    .satisfies(entry -> assertThat(entry.eventId()).isEqualTo(event.eventId()));
            assertThat(db.queryForObject("select count(*) from resolution_reversals where request_id=?",
                    Integer.class,event.aggregateId())).isOne();
            // Finish this test's pending item so other publisher fixtures start with an empty queue.
            when(kafka.send(anyString(),anyString(),anyString())).thenReturn(CompletableFuture.completedFuture(null));
            assertThat(publisher.publishNext()).isTrue();
        }
        assertThat(WorkspaceContext.schema()).isEqualTo(WorkspaceContext.LEGACY);
    }

    private String status(CorrectionEvent event) {
        return db.queryForObject("select status from correction_outbox where event_id=?",String.class,event.eventId());
    }
}
