package com.portfolio.billingreconciliation.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.domain.*;
import com.portfolio.billingreconciliation.domain.InvestigationCaseEntity.Severity;
import com.portfolio.billingreconciliation.repository.*;
import com.portfolio.billingreconciliation.web.dto.UpdateExceptionRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InvestigationCaseService {
    private final InvestigationCaseRepository cases;
    private final InvestigationNoteRepository notes;
    private final ReconciliationResultRepository results;
    private final DashboardService dashboard;
    private final AuditService audit;
    private final ObjectMapper json;

    public InvestigationCaseService(InvestigationCaseRepository cases, InvestigationNoteRepository notes,
            ReconciliationResultRepository results, DashboardService dashboard, AuditService audit, ObjectMapper json) {
        this.cases = cases;
        this.notes = notes;
        this.results = results;
        this.dashboard = dashboard;
        this.audit = audit;
        this.json = json;
    }

    void materialize(List<ReconciliationResultEntity> persisted, ScenarioExecutionEntity scenario, LedgerEvidence evidence) {
        Map<String, InvestigationCaseEntity> candidates = new LinkedHashMap<>();
        for (var result : persisted) {
            var references = evidence.forResult(result);
            try {
                String snapshot = json.writeValueAsString(references);
                String fingerprintEvidence = json.writeValueAsString(
                        references.stream().map(LedgerEvidence.Reference::withoutLinks).toList());
                String fingerprint = fingerprint(json.writeValueAsString(new FindingKey(result.getStatus(),
                        result.getOrderId(), result.getStatus() == ReconciliationStatus.DUPLICATE_PAYMENT
                                ? null : result.getPaymentId(), result.getReason(), fingerprintEvidence)));
                candidates.computeIfAbsent(fingerprint, key -> new InvestigationCaseEntity(result,
                        scenario == null ? null : scenario.getId(), key, snapshot, OperatorContext.actor()));
            } catch (JsonProcessingException ex) {
                throw new IllegalStateException("Could not snapshot investigation evidence.", ex);
            }
        }
        List<String> keys = new ArrayList<>(candidates.keySet());
        for (int start = 0; start < keys.size(); start += 500) {
            cases.existingFingerprints(keys.subList(start, Math.min(start + 500, keys.size())))
                    .forEach(candidates::remove);
        }
        cases.saveAll(candidates.values());
    }

    @Transactional(readOnly = true)
    public Page<CaseView> list(OperationalStatus status, Severity severity, ReconciliationStatus type,
            String assignee, UUID scenarioId, Pageable page) {
        return cases.search(status, severity, type, assignee, scenarioId != null, scenarioId, page).map(this::view);
    }

    @Transactional(readOnly = true)
    public CaseView get(UUID id) {
        return view(requireCase(id));
    }

    @Transactional
    public CaseView update(UUID id, Update update, boolean manager) {
        var item = cases.lockById(id).orElseThrow(() -> missing(id));
        if (update.title() != null) {
            item.setTitle(requireText(update.title(), 160, "Title"));
        }
        if (update.severity() != null) {
            item.setSeverity(update.severity());
        }
        if (update.status() != null && update.status() != OperationalStatus.OPEN
                && update.status() != OperationalStatus.INVESTIGATING) {
            throw new IllegalArgumentException("Case updates support OPEN and INVESTIGATING.");
        }
        if (update.status() != null || update.assignee() != null) {
            var source = results.lockById(item.getSource().getId()).orElseThrow();
            String assignee = update.assignee() == null ? source.getAssignee() : update.assignee();
            dashboard.updateException(source.getId(), new UpdateExceptionRequest(update.status(),
                    assignee, source.getOperationsNote(), source.getResolutionReason()), manager);
        }
        audit.record("CASE_UPDATED", "INVESTIGATION_CASE", id.toString(), "Investigation case updated.");
        cases.flush();
        return view(item);
    }

    @Transactional(readOnly = true)
    public List<LedgerEvidence.Reference> evidence(UUID id) {
        return readEvidence(requireCase(id));
    }

    @Transactional(readOnly = true)
    public EvidenceSnapshot evidenceSnapshot(UUID id) {
        var item = requireCase(id);
        var result = item.getSource();
        return new EvidenceSnapshot(item.getId(), item.getScenarioId(), result.getRun().getId(), result.getId(),
                result.getStatus(), result.getReason(), result.getMismatchAmount(), result.getCurrency(),
                result.getRun().getFinishedAt(), result.getExpectedSettlementDate(), readEvidence(item));
    }

    private List<LedgerEvidence.Reference> readEvidence(InvestigationCaseEntity item) {
        try {
            return json.readValue(item.getEvidence(), new TypeReference<>() {});
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not read investigation evidence.", ex);
        }
    }

    @Transactional(readOnly = true)
    public Page<Note> notes(UUID id, Pageable page) {
        requireCase(id);
        return notes.findByCaseId(id, page).map(this::note);
    }

    @Transactional
    public Note addNote(UUID id, String body) {
        requireCase(id);
        var saved = notes.save(new InvestigationNoteEntity(id, requireText(body, 2000, "Note"), OperatorContext.actor()));
        audit.record("CASE_NOTE_ADDED", "INVESTIGATION_CASE", id.toString(), "Investigation note added.");
        return note(saved);
    }

    private InvestigationCaseEntity requireCase(UUID id) {
        return cases.findById(id).orElseThrow(() -> missing(id));
    }

    private ResourceNotFoundException missing(UUID id) {
        return new ResourceNotFoundException("Unknown investigation case: " + id);
    }

    private CaseView view(InvestigationCaseEntity item) {
        var source = item.getSource();
        var updated = item.getUpdatedAt().isAfter(source.getUpdatedAt()) ? item.getUpdatedAt() : source.getUpdatedAt();
        return new CaseView(item.getId(), item.getTitle(), source.getStatus(), item.getSeverity(),
                source.getOperationalStatus(), source.getAssignee(), source.getRun().getId(), source.getId(),
                item.getScenarioId(), source.getReason(), item.getCreatedBy(), item.getCreatedAt(), updated,
                item.getVerifiedResolutionId());
    }

    private Note note(InvestigationNoteEntity saved) {
        return new Note(saved.getId(), saved.getBody(), saved.getActor(), saved.getCreatedAt());
    }

    private String requireText(String value, int max, String field) {
        if (value == null || value.isBlank() || value.trim().length() > max) {
            throw new IllegalArgumentException(field + " must be 1 to " + max + " characters.");
        }
        return value.trim();
    }

    private String fingerprint(String evidence) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(evidence.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record FindingKey(ReconciliationStatus type, String orderId, String paymentId,
            String reason, String evidence) {}

    public record Update(String title, Severity severity, OperationalStatus status, String assignee) {}
    public record Note(UUID id, String body, String actor, OffsetDateTime createdAt) {}
    public record CaseView(UUID id, String title, ReconciliationStatus type, Severity severity,
            OperationalStatus status, String assignee, Long runId, Long sourceResultId, UUID scenarioId,
            String reason, String createdBy, OffsetDateTime createdAt, OffsetDateTime updatedAt, UUID verifiedResolutionId) {}
    public record EvidenceSnapshot(UUID caseId, UUID scenarioId, long runId, long sourceResultId,
            ReconciliationStatus classification, String reason, BigDecimal mismatchAmount, String currency,
            OffsetDateTime runFinishedAt, LocalDate expectedSettlementDate, List<LedgerEvidence.Reference> references) {}
}
