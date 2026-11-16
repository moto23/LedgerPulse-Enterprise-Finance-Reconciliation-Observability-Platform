package com.portfolio.billingreconciliation.web.dto;

import java.util.List;

public record ImportQualitySummaryResponse(
        long recentJobCount,
        long completedJobCount,
        long failedJobCount,
        long rowsProcessed,
        long errorCount,
        double errorRate,
        List<ImportErrorColumnResponse> topErrorColumns) {
}
