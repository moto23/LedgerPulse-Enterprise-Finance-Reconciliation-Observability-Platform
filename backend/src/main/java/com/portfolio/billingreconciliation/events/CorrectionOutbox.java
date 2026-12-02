package com.portfolio.billingreconciliation.events;

import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import jakarta.persistence.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Entity
@Table(name = "correction_outbox")
public class CorrectionOutbox {
    @Id private UUID eventId;
    private String eventType;
    private int schemaVersion;
    private String workspace;
    private UUID aggregateId;
    private UUID correlationId;
    private Instant occurredAt;
    private String action;
    private String status;
    private int failures;
    private Instant nextAttemptAt;
    private Instant publishedAt;
    private String lastFailure;

    protected CorrectionOutbox() {}

    public CorrectionOutbox(UUID resolution, UUID caseId, String action) {
        this.eventId = UUID.randomUUID();
        this.eventType = CorrectionEvent.TYPE;
        this.schemaVersion = 1;
        this.workspace = WorkspaceContext.schema();
        this.aggregateId = resolution;
        this.correlationId = caseId;
        this.occurredAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        this.action = action;
        this.status = "PENDING";
        this.nextAttemptAt = occurredAt;
    }

    public CorrectionEvent event() {
        return new CorrectionEvent(eventId, eventType, schemaVersion, workspace, aggregateId, correlationId,
                occurredAt, new CorrectionEvent.Payload(action));
    }

    void published() {
        status = "PUBLISHED";
        publishedAt = Instant.now();
        lastFailure = null;
    }

    boolean failed(String cause) {
        lastFailure = cause;
        failures++;
        if (failures >= 5) {
            status = "FAILED";
            return false;
        }
        nextAttemptAt = Instant.now().plusSeconds(1L << (failures - 1));
        return true;
    }
}
