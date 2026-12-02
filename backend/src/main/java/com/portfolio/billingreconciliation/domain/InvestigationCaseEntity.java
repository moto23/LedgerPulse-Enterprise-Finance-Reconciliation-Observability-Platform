package com.portfolio.billingreconciliation.domain;

import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "investigation_cases")
public class InvestigationCaseEntity extends AuditedEntity {
    public enum Severity { MEDIUM, HIGH }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "source_result_id")
    private ReconciliationResultEntity source;
    private UUID scenarioId;
    private UUID verifiedResolutionId;

    public UUID getVerifiedResolutionId() { return verifiedResolutionId; }
    public void markVerified(UUID requestId) { verifiedResolutionId = requestId; }
    private String fingerprint;
    private String title;
    @Enumerated(EnumType.STRING)
    private Severity severity;
    @Column(columnDefinition = "text")
    private String evidence;
    private String createdBy;

    protected InvestigationCaseEntity() {}

    public InvestigationCaseEntity(ReconciliationResultEntity source, UUID scenarioId, String fingerprint,
            String evidence, String createdBy) {
        this.source = source;
        this.scenarioId = scenarioId;
        this.fingerprint = fingerprint;
        this.evidence = evidence;
        this.createdBy = createdBy;
        this.title = source.getStatus().name().replace('_', ' ') + " · "
                + (source.getOrderId() != null ? source.getOrderId() : source.getPaymentId());
        this.severity = switch (source.getStatus()) {
            case DUPLICATE_PAYMENT, REFUND_MISMATCH -> Severity.HIGH;
            default -> Severity.MEDIUM;
        };
    }

    public UUID getId() { return id; }
    public ReconciliationResultEntity getSource() { return source; }
    public UUID getScenarioId() { return scenarioId; }
    public String getTitle() { return title; }
    public Severity getSeverity() { return severity; }
    public String getEvidence() { return evidence; }
    public String getCreatedBy() { return createdBy; }
    public void setTitle(String title) { this.title = title; }
    public void setSeverity(Severity severity) { this.severity = severity; }
}
