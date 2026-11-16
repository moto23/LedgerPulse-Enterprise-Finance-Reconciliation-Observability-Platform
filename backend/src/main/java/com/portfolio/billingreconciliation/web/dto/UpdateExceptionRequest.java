package com.portfolio.billingreconciliation.web.dto;

import com.portfolio.billingreconciliation.domain.OperationalStatus;

public record UpdateExceptionRequest(
        OperationalStatus operationalStatus,
        String assignee,
        String operationsNote,
        String resolutionReason) {
}
