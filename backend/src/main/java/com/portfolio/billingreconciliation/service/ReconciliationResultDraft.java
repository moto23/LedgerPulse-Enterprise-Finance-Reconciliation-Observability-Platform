package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

public record ReconciliationResultDraft(
        ReconciliationStatus status,
        String orderId,
        String paymentId,
        String reason,
        BigDecimal orderAmount,
        BigDecimal paidAmount,
        BigDecimal refundedAmount,
        BigDecimal mismatchAmount,
        String currency,
        LocalDate expectedSettlementDate,
        OffsetDateTime actualSettlementAt) {
}
