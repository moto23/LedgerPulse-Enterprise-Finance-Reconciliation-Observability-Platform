package com.portfolio.billingreconciliation.events;

import com.portfolio.billingreconciliation.workspace.WorkspaceCatalog;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import io.micrometer.core.instrument.*;
import org.springframework.stereotype.Component;

@Component
class EventMetrics {
    final Counter published, publishFailures, retries, processed, duplicates, consumerFailures, quarantined;

    EventMetrics(MeterRegistry metrics, WorkspaceCatalog catalog, OutboxRepository outbox) {
        published = metrics.counter("ledgerpulse.events.published");
        publishFailures = metrics.counter("ledgerpulse.events.publication.failures");
        retries = metrics.counter("ledgerpulse.events.publication.retries.scheduled");
        processed = metrics.counter("ledgerpulse.events.processed");
        duplicates = metrics.counter("ledgerpulse.events.duplicates");
        consumerFailures = metrics.counter("ledgerpulse.events.consumer.failures");
        quarantined = metrics.counter("ledgerpulse.events.quarantined");
        for (String state : new String[]{"PENDING", "FAILED"}) {
            Gauge.builder("ledgerpulse.outbox.rows", () -> {
                long count = 0;
                for (var schema : catalog.activeEventSchemas()) {
                    try (var scope = WorkspaceContext.open(schema)) { count += outbox.countByStatus(state); }
                }
                return count;
            }).tag("state", state).register(metrics);
        }
    }
}
