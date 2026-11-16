package com.portfolio.billingreconciliation.web.dto;

import java.math.BigDecimal;
import java.util.Map;

public record DashboardSummaryResponse(
        Long runId,
        long totalOrders,
        long matchedCount,
        long exceptionCount,
        BigDecimal totalOrderAmount,
        BigDecimal totalPaidAmount,
        BigDecimal totalMismatchAmount,
        Map<String, Long> statusBreakdown) {
}
