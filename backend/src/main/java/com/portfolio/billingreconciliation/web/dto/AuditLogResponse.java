package com.portfolio.billingreconciliation.web.dto;

import java.time.OffsetDateTime;

public record AuditLogResponse(
        Long id,
        String actor,
        String action,
        String entityType,
        String entityId,
        String message,
        OffsetDateTime createdAt) {
}
