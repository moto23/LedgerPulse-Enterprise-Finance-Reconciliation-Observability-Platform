package com.portfolio.billingreconciliation.web.dto;

import java.time.OffsetDateTime;

public record ImportJobResponse(
        Long id,
        String importType,
        String filename,
        String status,
        int rowsProcessed,
        int errorCount,
        Long durationMs,
        String fileHash,
        String sourceBatchId,
        String idempotencyKey,
        String message,
        OffsetDateTime createdAt) {
}
