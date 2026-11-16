package com.portfolio.billingreconciliation.web.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

public record ExceptionResponse(
        Long id,
        String status,
        String orderId,
        String paymentId,
        String reason,
        BigDecimal orderAmount,
        BigDecimal paidAmount,
        BigDecimal refundedAmount,
        BigDecimal mismatchAmount,
        String currency,
        LocalDate expectedSettlementDate,
        OffsetDateTime actualSettlementAt,
        String operationalStatus,
        String assignee,
        String operationsNote,
        String resolutionReason,
        OffsetDateTime resolvedAt,
        OffsetDateTime createdAt) {
}
