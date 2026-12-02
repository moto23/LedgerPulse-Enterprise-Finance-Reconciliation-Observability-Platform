package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.workspace.WorkspaceCatalog;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "billing.reconciliation.worker-enabled", matchIfMissing = true)
class ReconciliationWorker {
    private static final Logger log = LoggerFactory.getLogger(ReconciliationWorker.class);
    private final ReconciliationService reconciliationService;
    private final WorkspaceCatalog workspaces;

    ReconciliationWorker(ReconciliationService reconciliationService, WorkspaceCatalog workspaces) {
        this.reconciliationService = reconciliationService;
        this.workspaces = workspaces;
    }

    @Scheduled(fixedDelayString = "${billing.reconciliation.poll-delay-ms:1000}")
    void poll() {
        for (String schema : workspaces.activeEventSchemas()) {
            try (var ignored = WorkspaceContext.open(schema)) {
                reconciliationService.processPendingRun();
            } catch (RuntimeException ex) {
                log.error("Reconciliation poll failed for workspace {}", schema, ex);
            }
        }
    }
}
