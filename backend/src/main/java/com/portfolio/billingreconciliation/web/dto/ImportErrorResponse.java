package com.portfolio.billingreconciliation.web.dto;

import java.time.OffsetDateTime;

public record ImportErrorResponse(
        Long id,
        Long jobId,
        long rowNumber,
        String columnName,
        String errorMessage,
        String rawRecord,
        OffsetDateTime createdAt) {
}
