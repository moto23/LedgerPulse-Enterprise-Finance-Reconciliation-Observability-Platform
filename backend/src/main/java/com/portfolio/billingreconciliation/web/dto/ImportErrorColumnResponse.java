package com.portfolio.billingreconciliation.web.dto;

public record ImportErrorColumnResponse(
        String columnName,
        long errorCount) {
}
