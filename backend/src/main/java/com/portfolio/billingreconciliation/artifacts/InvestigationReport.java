package com.portfolio.billingreconciliation.artifacts;

import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.service.ResolutionService;
import com.portfolio.billingreconciliation.service.ResolutionSimulator;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record InvestigationReport(int schemaVersion, String workspace, UUID caseId, UUID resolutionId, long runId,
        long resultId, ReconciliationStatus discrepancy, BigDecimal mismatchAmount, List<String> evidenceIds,
        boolean evidenceTruncated, String action, String simulationVersion, ResolutionSimulator.State verifiedOutcome,
        List<Decision> audit) {
    public record Decision(ResolutionService.Status status, String actor, OffsetDateTime at) {}
}
