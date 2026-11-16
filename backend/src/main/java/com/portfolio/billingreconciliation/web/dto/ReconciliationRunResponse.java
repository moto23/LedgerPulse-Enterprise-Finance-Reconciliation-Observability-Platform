package com.portfolio.billingreconciliation.web.dto;

import java.time.OffsetDateTime;
import java.math.BigDecimal;
import java.time.LocalDate;

public record ReconciliationRunResponse(
        Long id,
        String status,
        OffsetDateTime startedAt,
        OffsetDateTime finishedAt,
        LocalDate businessDate,
        String provider,
        String currency,
        String cutoffTimezone,
        int settlementGraceDays,
        BigDecimal refundToleranceAmount,
        int totalOrders,
        int totalPayments,
        int matchedCount,
        int exceptionCount,
        int resultCount,
        Long durationMs,
        int progressPercent,
        boolean cancelRequested,
        String errorMessage,
        String ruleVersion,
        String datasetSnapshot,
        String configHash) {
}
