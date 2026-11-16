package com.portfolio.billingreconciliation.domain;

public enum ReconciliationStatus {
    MATCHED,
    UNMATCHED_ORDER,
    ORPHAN_PAYMENT,
    AMOUNT_MISMATCH,
    DUPLICATE_PAYMENT,
    REFUND_MISMATCH,
    SETTLEMENT_DELAYED
}
