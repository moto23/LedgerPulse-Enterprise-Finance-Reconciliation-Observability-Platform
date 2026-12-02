package com.portfolio.billingreconciliation.events;

import com.portfolio.billingreconciliation.workspace.WorkspaceCatalog;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="app.events.enabled", havingValue="true")
class OutboxPoller {
    private static final Logger log = LoggerFactory.getLogger(OutboxPoller.class);
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("correction-outbox").factory());
    private final WorkspaceCatalog catalog;
    private final OutboxPublisher publisher;
    private final long interval;

    OutboxPoller(WorkspaceCatalog catalog, OutboxPublisher publisher,
            @Value("${app.events.poll-ms:1000}") long interval) {
        this.catalog = catalog;
        this.publisher = publisher;
        this.interval = interval;
    }

    @PostConstruct void start() {
        executor.scheduleWithFixedDelay(this::poll, interval, interval, TimeUnit.MILLISECONDS);
    }

    private void poll() {
        try {
            for (String schema : catalog.activeEventSchemas()) {
                if (Thread.currentThread().isInterrupted()) return;
                try (var scope = WorkspaceContext.open(schema)) {
                    publisher.publishNext();
                } catch (RuntimeException ex) {
                    log.warn("Outbox poll failed for {} ({})", schema, ex.getClass().getSimpleName());
                }
            }
        } catch (RuntimeException ex) {
            log.warn("Workspace catalog unavailable for outbox polling ({})", ex.getClass().getSimpleName());
        }
    }

    @PreDestroy void stop() { executor.shutdownNow(); }
}
