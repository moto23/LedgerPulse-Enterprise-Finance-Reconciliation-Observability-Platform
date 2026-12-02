package com.portfolio.billingreconciliation.investigation;

import com.portfolio.billingreconciliation.domain.OperationalStatus;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.domain.ScenarioType;
import com.portfolio.billingreconciliation.events.InvestigationActivity;
import com.portfolio.billingreconciliation.service.CaseEvidenceProjection;
import com.portfolio.billingreconciliation.service.ResolutionSimulator;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record EvidencePacket(int schemaVersion, CaseIdentity investigation, List<Observation> observations,
        List<CaseEvidenceProjection.Edge> relationships, List<TimelineEvent> timeline,
        List<CaseEvidenceProjection.CurrencyState> historicalReplayState,
        List<InvestigationActivity.Entry> recordedActivity, ResolutionContext resolution,
        List<String> policyReferences, List<com.portfolio.billingreconciliation.artifacts.PolicyRetrieval.Passage> policies,
        List<String> limitations) {
    public record Versioned(String packetVersion, EvidencePacket packet) {}
    public record CaseIdentity(UUID caseId, long runId, long resultId, UUID scenarioId, ScenarioType scenario,
            ReconciliationStatus classification, OperationalStatus status, BigDecimal mismatchAmount, String currency,
            LocalDate expectedSettlementDate) {}
    public record Observation(String id, String type, String label, String amount, String currency,
            String status, OffsetDateTime timestamp) {}
    public record TimelineEvent(String id, String type, OffsetDateTime timestamp, String provenance,
            List<String> evidenceIds) {}
    public record ResolutionContext(List<String> availableActions, String validation, String simulationVersion,
            ResolutionSimulator.State currentStateCheckedBySimulator, ResolutionSimulator.State hypotheticalState,
            UUID verifiedResolutionId, ResolutionSimulator.State verifiedStateAtExecution) {}
}
