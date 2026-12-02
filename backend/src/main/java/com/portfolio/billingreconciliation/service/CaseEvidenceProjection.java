package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.domain.AuditLogEntity;
import com.portfolio.billingreconciliation.repository.AuditLogRepository;
import com.portfolio.billingreconciliation.service.InvestigationCaseService.EvidenceSnapshot;
import com.portfolio.billingreconciliation.service.LedgerEvidence.Reference;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class CaseEvidenceProjection {
    private static final int EVIDENCE_LIMIT = 200;
    private static final int AUDIT_LIMIT = 50;
    private static final Comparator<OffsetDateTime> TIME = Comparator.nullsLast(
            Comparator.comparing(OffsetDateTime::toInstant));
    private final InvestigationCaseService cases;
    private final AuditLogRepository audit;

    public CaseEvidenceProjection(InvestigationCaseService cases, AuditLogRepository audit) {
        this.cases = cases;
        this.audit = audit;
    }

    public Graph graph(UUID caseId) {
        Context context = load(caseId);
        var snapshot = context.snapshot();
        String exceptionId = exceptionId(snapshot);
        String classification = snapshot.classification().name();
        List<Node> nodes = new ArrayList<>();
        List<Edge> edges = new ArrayList<>();
        nodes.add(new Node(exceptionId, "EXCEPTION", classification.replace('_', ' '),
                amount(snapshot.mismatchAmount()), snapshot.currency(), classification, snapshot.runFinishedAt(),
                snapshot.expectedSettlementDate(), exceptionId, List.of(classification)));
        // Use all snapshotted identifiers to detect ambiguity even when a duplicate falls outside the cap.
        Map<String, List<Reference>> orders = byIdentifier(context.allEvidence(), "ORDER");
        Map<String, List<Reference>> payments = byIdentifier(context.allEvidence(), "PAYMENT");
        var visibleIds = context.evidence().stream().map(Reference::evidenceId).collect(Collectors.toSet());
        for (Reference reference : context.evidence()) {
            String id = reference.evidenceId();
            nodes.add(new Node(id, reference.kind(), reference.identifier(), amount(reference.amount()),
                    reference.currency(), "OBSERVED", reference.occurredAt(), null, id,
                    List.of("RELATED_TO_" + classification)));
            edges.add(edge(exceptionId, id, "EXCEPTION_EVIDENCE"));
            if (reference.kind().equals("PAYMENT")) {
                link(edges, orders, reference.orderIdentifier(), id, "ORDER_PAYMENT", visibleIds);
            } else if (reference.kind().equals("REFUND") || reference.kind().equals("SETTLEMENT")) {
                link(edges, payments, reference.paymentIdentifier(), id,
                        "PAYMENT_" + reference.kind(), visibleIds);
            }
        }
        for (var row : context.auditEvents()) {
            String id = auditId(row);
            nodes.add(new Node(id, "EVENT", auditDescription(row), null, null, "RECORDED",
                    row.getCreatedAt(), null, id, List.of()));
            edges.add(edge(id, exceptionId, "CASE_CONTEXT"));
        }
        return new Graph(caseId, snapshot.runId(), snapshot.scenarioId(), nodes, edges, context.coverage());
    }

    public Timeline timeline(UUID caseId, int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new IllegalArgumentException("Use a nonnegative page and a size of 1 to 100.");
        }
        Context context = load(caseId);
        var snapshot = context.snapshot();
        String exceptionId = exceptionId(snapshot);
        List<EventSource> sequence = new ArrayList<>();
        for (var row : context.evidence()) {
            sequence.add(new EventSource("observed:" + row.evidenceId(), row.kind() + "_OBSERVED",
                    row.occurredAt(), "LEDGER_OBSERVATION", List.of(row.evidenceId()),
                    "Observed " + row.kind().toLowerCase(java.util.Locale.ROOT) + " " + row.identifier() + ".", row));
        }
        var findingEvidence = new ArrayList<String>();
        findingEvidence.add(exceptionId);
        context.evidence().stream().map(Reference::evidenceId).forEach(findingEvidence::add);
        sequence.add(new EventSource("observed:" + exceptionId, "EXCEPTION_OBSERVED",
                snapshot.runFinishedAt(), "DERIVED", findingEvidence, snapshot.reason(), null));
        for (var row : context.auditEvents()) {
            sequence.add(new EventSource(auditId(row), row.getAction(), row.getCreatedAt(), "RECORDED_AUDIT",
                    List.of(auditId(row), exceptionId), auditDescription(row), null));
        }
        sequence.sort(Comparator.comparing(EventSource::timestamp, TIME).thenComparing(EventSource::id));
        Map<String, Totals> totals = new TreeMap<>();
        List<Event> items = new ArrayList<>();
        long start = (long) page * size;
        int end = (int) Math.min(start + size, sequence.size());
        for (int index = 0; index < end; index++) {
            var event = sequence.get(index);
            Reference row = event.financial();
            Change change = null;
            if (replayable(row)) {
                totals.computeIfAbsent(row.currency(), ignored -> new Totals()).observe(row);
                change = new Change(row.kind(), row.currency(), amount(row.amount()));
            }
            if (index >= start) {
                List<CurrencyState> state = event.timestamp() == null ? null : totals.entrySet().stream()
                        .map(entry -> entry.getValue().view(entry.getKey())).toList();
                items.add(new Event(event.id(), event.type(), event.timestamp(), event.provenance(),
                        event.evidenceIds(), event.description(), change, state));
            }
        }
        return new Timeline(caseId, snapshot.runId(), snapshot.scenarioId(), items, page, size, sequence.size(),
                (sequence.size() + size - 1) / size, context.coverage());
    }

    private Context load(UUID caseId) {
        EvidenceSnapshot snapshot = cases.evidenceSnapshot(caseId);
        Map<String, Reference> unique = new LinkedHashMap<>();
        snapshot.references().forEach(ref -> unique.putIfAbsent(ref.evidenceId(), ref));
        var evidence = unique.values().stream()
                .sorted(Comparator.comparing(Reference::occurredAt, TIME).thenComparing(Reference::evidenceId))
                .toList();
        var events = audit.findCaseEvents(caseId.toString(), Long.toString(snapshot.sourceResultId()),
                Long.toString(snapshot.runId()), snapshot.scenarioId() == null ? "" : snapshot.scenarioId().toString(),
                PageRequest.of(0, AUDIT_LIMIT + 1));
        var coverage = new Coverage(Math.max(0, evidence.size() - EVIDENCE_LIMIT), events.size() > AUDIT_LIMIT,
                evidence.stream().filter(reference -> !replayable(reference)).count());
        return new Context(snapshot, evidence, evidence.subList(0, Math.min(evidence.size(), EVIDENCE_LIMIT)),
                events.subList(0, Math.min(events.size(), AUDIT_LIMIT)), coverage);
    }

    private static boolean replayable(Reference row) {
        return row != null && row.occurredAt() != null && row.amount() != null
                && row.currency() != null && !row.currency().isBlank()
                && switch (row.kind()) {
                    case "ORDER", "PAYMENT", "REFUND", "SETTLEMENT" -> true;
                    default -> false;
                };
    }

    private static Map<String, List<Reference>> byIdentifier(List<Reference> evidence, String kind) {
        return evidence.stream().filter(reference -> reference.kind().equals(kind) && reference.identifier() != null)
                .collect(Collectors.groupingBy(Reference::identifier));
    }

    private static void link(List<Edge> edges, Map<String, List<Reference>> byIdentifier, String parentIdentifier,
            String child, String type, java.util.Set<String> visibleIds) {
        var parents = byIdentifier.get(parentIdentifier);
        if (parents != null && parents.size() == 1) {
            String parent = parents.getFirst().evidenceId();
            if (visibleIds.contains(parent)) {
                edges.add(edge(parent, child, type));
            }
        }
    }

    private static String exceptionId(EvidenceSnapshot snapshot) {
        return "EXCEPTION:" + snapshot.sourceResultId();
    }

    private static String auditId(AuditLogEntity row) {
        return "AUDIT:" + row.getId();
    }

    private static Edge edge(String source, String target, String type) {
        return new Edge(type + "/" + source + "/" + target, source, target, type);
    }

    private static String amount(BigDecimal amount) {
        return amount == null ? null : amount.toPlainString();
    }

    private static String auditDescription(AuditLogEntity row) {
        return switch (row.getAction()) {
            case "SCENARIO_QUEUED" -> "Scenario queued.";
            case "RECONCILIATION_STARTED" -> "Reconciliation queued.";
            case "RECONCILIATION_COMPLETED" -> "Reconciliation completed.";
            case "EXCEPTION_UPDATED" -> "Exception workflow updated.";
            case "CASE_UPDATED" -> "Case updated.";
            case "CASE_NOTE_ADDED" -> "Investigation note added.";
            default -> throw new IllegalStateException("Unexpected case event type.");
        };
    }

    private static final class Totals {
        private BigDecimal ordered = BigDecimal.ZERO;
        private BigDecimal paid = BigDecimal.ZERO;
        private BigDecimal refunded = BigDecimal.ZERO;
        private BigDecimal settled = BigDecimal.ZERO;

        void observe(Reference row) {
            switch (row.kind()) {
                case "ORDER" -> ordered = ordered.add(row.amount());
                case "PAYMENT" -> paid = paid.add(row.amount());
                case "REFUND" -> refunded = refunded.add(row.amount());
                case "SETTLEMENT" -> settled = settled.add(row.amount());
                default -> throw new IllegalArgumentException("Unsupported financial evidence.");
            }
        }

        CurrencyState view(String currency) {
            return new CurrencyState(currency, amount(ordered), amount(paid), amount(refunded), amount(settled),
                    amount(paid.subtract(refunded)));
        }
    }

    private record Context(EvidenceSnapshot snapshot, List<Reference> allEvidence, List<Reference> evidence,
            List<AuditLogEntity> auditEvents, Coverage coverage) {}
    private record EventSource(String id, String type, OffsetDateTime timestamp, String provenance,
            List<String> evidenceIds, String description, Reference financial) {}

    public record Coverage(int omittedEvidence, boolean auditTruncated, long unreplayableEvidence) {}
    public record Node(String id, String type, String label, String amount, String currency, String status,
            OffsetDateTime timestamp, LocalDate expectedSettlementDate, String evidenceId, List<String> anomalies) {}
    public record Edge(String id, String source, String target, String type) {}
    public record Graph(UUID caseId, long runId, UUID scenarioId, List<Node> nodes, List<Edge> edges, Coverage coverage) {}
    public record CurrencyState(String currency, String ordered, String paid, String refunded, String settled,
            String netCaptured) {}
    public record Change(String bucket, String currency, String amount) {}
    public record Event(String id, String type, OffsetDateTime timestamp, String provenance,
            List<String> evidenceIds, String description, Change change, List<CurrencyState> stateAfter) {}
    public record Timeline(UUID caseId, long runId, UUID scenarioId, List<Event> items, int page, int size,
            int totalElements, int totalPages, Coverage coverage) {}
}
