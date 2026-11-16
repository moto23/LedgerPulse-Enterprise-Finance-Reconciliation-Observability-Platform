package com.portfolio.billingreconciliation.web.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

public record ReconciliationRunRequest(
        LocalDate businessDate,
        String provider,
        String currency,
        String cutoffTimezone,
        Integer settlementGraceDays,
        BigDecimal refundToleranceAmount) {
}
