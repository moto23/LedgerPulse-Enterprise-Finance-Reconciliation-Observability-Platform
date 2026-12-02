package com.portfolio.billingreconciliation.domain;

public enum ScenarioType {
    DUPLICATE_PAYMENT(ReconciliationStatus.DUPLICATE_PAYMENT, "Two captures for one order"),
    MISSING_SETTLEMENT(ReconciliationStatus.SETTLEMENT_DELAYED, "Captured payment with no settlement after its due date"),
    DUPLICATE_REFUND(ReconciliationStatus.REFUND_MISMATCH, "Two refunds whose sum exceeds a single capture");

    private final ReconciliationStatus expectedStatus;
    private final String description;

    ScenarioType(ReconciliationStatus expectedStatus, String description) {
        this.expectedStatus = expectedStatus;
        this.description = description;
    }

    public ReconciliationStatus expectedStatus() { return expectedStatus; }
    public String description() { return description; }
}
