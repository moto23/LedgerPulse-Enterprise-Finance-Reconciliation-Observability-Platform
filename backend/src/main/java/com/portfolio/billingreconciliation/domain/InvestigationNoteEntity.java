package com.portfolio.billingreconciliation.domain;

import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "investigation_notes")
public class InvestigationNoteEntity extends AuditedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    private UUID caseId;
    private String body;
    private String actor;

    protected InvestigationNoteEntity() {}

    public InvestigationNoteEntity(UUID caseId, String body, String actor) {
        this.caseId = caseId;
        this.body = body;
        this.actor = actor;
    }

    public UUID getId() { return id; }
    public String getBody() { return body; }
    public String getActor() { return actor; }
}
