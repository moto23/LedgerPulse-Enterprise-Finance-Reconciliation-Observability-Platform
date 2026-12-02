package com.portfolio.billingreconciliation.events;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.util.concurrent.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OutboxPublisher {
    private enum Outcome { EMPTY, PUBLISHED, RETRY, FAILED }
    private final OutboxRepository outbox;
    private final KafkaTemplate<String,String> kafka;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final EventMetrics metrics;
    private final String topic;

    OutboxPublisher(OutboxRepository outbox, KafkaTemplate<String,String> kafka, ObjectMapper json,
            PlatformTransactionManager manager, EventMetrics metrics,
            @Value("${app.events.topic:ledgerpulse.corrections.v1}") String topic) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.json = json;
        this.tx = new TransactionTemplate(manager);
        this.tx.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
        this.metrics = metrics;
        this.topic = topic;
    }

    public boolean publishNext() {
        Outcome result = tx.execute(status -> outbox.claim().map(this::send).orElse(Outcome.EMPTY));
        if (result == Outcome.PUBLISHED) metrics.published.increment();
        if (result == Outcome.RETRY || result == Outcome.FAILED) metrics.publishFailures.increment();
        if (result == Outcome.RETRY) metrics.retries.increment();
        return result != Outcome.EMPTY;
    }

    private Outcome send(CorrectionOutbox row) {
        var event = row.event();
        if (!WorkspaceContext.schema().equals(event.workspace())) throw new IllegalStateException("Invalid outbox workspace");
        try {
            kafka.send(topic, event.key(), json.writeValueAsString(event)).get(6, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while awaiting broker acknowledgement", e);
        } catch (ExecutionException | TimeoutException | RuntimeException | JsonProcessingException e) {
            return row.failed(e.getClass().getSimpleName()) ? Outcome.RETRY : Outcome.FAILED;
        }
        row.published();
        return Outcome.PUBLISHED;
    }
}
