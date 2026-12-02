package com.portfolio.billingreconciliation.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.math.BigDecimal;
import java.time.LocalDate;

@Entity
@Table(name = "reconciliation_runs")
public class ReconciliationRunEntity extends AuditedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private JobStatus status;

    @Column(name = "started_at", nullable = false)
    private OffsetDateTime startedAt;

    @Column(name = "requested_by", nullable = false, length = 64)
    private String requestedBy = "system";

    @Column(name = "execution_started_at")
    private OffsetDateTime executionStartedAt;

    @Column(name = "finished_at")
    private OffsetDateTime finishedAt;

    @Column(name = "total_orders", nullable = false)
    private int totalOrders;

    @Column(name = "total_payments", nullable = false)
    private int totalPayments;

    @Column(name = "exception_count", nullable = false)
    private int exceptionCount;

    @Column(name = "matched_count", nullable = false)
    private int matchedCount;

    @Column(name = "result_count", nullable = false)
    private int resultCount;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "business_date")
    private LocalDate businessDate;

    private String provider;

    @Column(name = "scope_currency")
    private String scopeCurrency;

    @Column(name = "cutoff_timezone")
    private String cutoffTimezone;

    @Column(name = "settlement_grace_days", nullable = false)
    private int settlementGraceDays;

    @Column(name = "refund_tolerance_amount", nullable = false)
    private BigDecimal refundToleranceAmount = BigDecimal.ZERO.setScale(2);

    @Column(name = "progress_percent", nullable = false)
    private int progressPercent;

    @Column(name = "cancel_requested", nullable = false)
    private boolean cancelRequested;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    @Column(name = "rule_version", nullable = false)
    private String ruleVersion = "2026.06";

    @Column(name = "dataset_snapshot", length = 2000)
    private String datasetSnapshot;

    @Column(name = "config_hash")
    private String configHash;

    public Long getId() {
        return id;
    }

    public JobStatus getStatus() {
        return status;
    }

    public void setStatus(JobStatus status) {
        this.status = status;
    }

    public OffsetDateTime getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(OffsetDateTime startedAt) {
        this.startedAt = startedAt;
    }

    public String getRequestedBy() {
        return requestedBy;
    }

    public void setRequestedBy(String requestedBy) {
        this.requestedBy = requestedBy;
    }

    public OffsetDateTime getExecutionStartedAt() {
        return executionStartedAt;
    }

    public OffsetDateTime getFinishedAt() {
        return finishedAt;
    }

    public void setFinishedAt(OffsetDateTime finishedAt) {
        this.finishedAt = finishedAt;
    }

    public int getTotalOrders() {
        return totalOrders;
    }

    public void setTotalOrders(int totalOrders) {
        this.totalOrders = totalOrders;
    }

    public int getTotalPayments() {
        return totalPayments;
    }

    public void setTotalPayments(int totalPayments) {
        this.totalPayments = totalPayments;
    }

    public int getExceptionCount() {
        return exceptionCount;
    }

    public void setExceptionCount(int exceptionCount) {
        this.exceptionCount = exceptionCount;
    }

    public int getMatchedCount() {
        return matchedCount;
    }

    public void setMatchedCount(int matchedCount) {
        this.matchedCount = matchedCount;
    }

    public int getResultCount() {
        return resultCount;
    }

    public void setResultCount(int resultCount) {
        this.resultCount = resultCount;
    }

    public Long getDurationMs() {
        return durationMs;
    }

    public void setDurationMs(Long durationMs) {
        this.durationMs = durationMs;
    }

    public LocalDate getBusinessDate() {
        return businessDate;
    }

    public void setBusinessDate(LocalDate businessDate) {
        this.businessDate = businessDate;
    }

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public String getScopeCurrency() {
        return scopeCurrency;
    }

    public void setScopeCurrency(String scopeCurrency) {
        this.scopeCurrency = scopeCurrency;
    }

    public String getCutoffTimezone() {
        return cutoffTimezone;
    }

    public void setCutoffTimezone(String cutoffTimezone) {
        this.cutoffTimezone = cutoffTimezone;
    }

    public int getSettlementGraceDays() {
        return settlementGraceDays;
    }

    public void setSettlementGraceDays(int settlementGraceDays) {
        this.settlementGraceDays = settlementGraceDays;
    }

    public BigDecimal getRefundToleranceAmount() {
        return refundToleranceAmount;
    }

    public void setRefundToleranceAmount(BigDecimal refundToleranceAmount) {
        this.refundToleranceAmount = refundToleranceAmount;
    }

    public int getProgressPercent() {
        return progressPercent;
    }

    public void setProgressPercent(int progressPercent) {
        this.progressPercent = progressPercent;
    }

    public boolean isCancelRequested() {
        return cancelRequested;
    }

    public void setCancelRequested(boolean cancelRequested) {
        this.cancelRequested = cancelRequested;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public String getRuleVersion() {
        return ruleVersion;
    }

    public void setRuleVersion(String ruleVersion) {
        this.ruleVersion = ruleVersion;
    }

    public String getDatasetSnapshot() {
        return datasetSnapshot;
    }

    public void setDatasetSnapshot(String datasetSnapshot) {
        this.datasetSnapshot = datasetSnapshot;
    }

    public String getConfigHash() {
        return configHash;
    }

    public void setConfigHash(String configHash) {
        this.configHash = configHash;
    }
}
