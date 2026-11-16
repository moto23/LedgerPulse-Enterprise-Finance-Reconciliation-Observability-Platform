package com.portfolio.billingreconciliation.web.dto;

import java.time.OffsetDateTime;

public record ExceptionWorkflowEventResponse(
        Long id,
        Long resultId,
        String fromStatus,
        String toStatus,
        String assigneeBefore,
        String assigneeAfter,
        String note,
        String resolutionReason,
        String actor,
        OffsetDateTime createdAt) {
}
