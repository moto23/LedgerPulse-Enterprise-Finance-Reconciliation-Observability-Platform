package com.portfolio.billingreconciliation.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

@Entity
@Table(name = "exception_workflow_events")
public class ExceptionWorkflowEventEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "result_id", nullable = false)
    private ReconciliationResultEntity result;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status")
    private OperationalStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false)
    private OperationalStatus toStatus;

    @Column(name = "assignee_before")
    private String assigneeBefore;

    @Column(name = "assignee_after")
    private String assigneeAfter;

    @Column(length = 1000)
    private String note;

    @Column(name = "resolution_reason", length = 1000)
    private String resolutionReason;

    @Column(nullable = false)
    private String actor;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @PrePersist
    void onCreate() {
        createdAt = OffsetDateTime.now();
    }

    public Long getId() {
        return id;
    }

    public ReconciliationResultEntity getResult() {
        return result;
    }

    public void setResult(ReconciliationResultEntity result) {
        this.result = result;
    }

    public OperationalStatus getFromStatus() {
        return fromStatus;
    }

    public void setFromStatus(OperationalStatus fromStatus) {
        this.fromStatus = fromStatus;
    }

    public OperationalStatus getToStatus() {
        return toStatus;
    }

    public void setToStatus(OperationalStatus toStatus) {
        this.toStatus = toStatus;
    }

    public String getAssigneeBefore() {
        return assigneeBefore;
    }

    public void setAssigneeBefore(String assigneeBefore) {
        this.assigneeBefore = assigneeBefore;
    }

    public String getAssigneeAfter() {
        return assigneeAfter;
    }

    public void setAssigneeAfter(String assigneeAfter) {
        this.assigneeAfter = assigneeAfter;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public String getResolutionReason() {
        return resolutionReason;
    }

    public void setResolutionReason(String resolutionReason) {
        this.resolutionReason = resolutionReason;
    }

    public String getActor() {
        return actor;
    }

    public void setActor(String actor) {
        this.actor = actor;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
