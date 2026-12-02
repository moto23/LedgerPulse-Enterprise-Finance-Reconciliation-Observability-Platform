package com.portfolio.billingreconciliation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.repository.AuditLogRepository;
import com.portfolio.billingreconciliation.service.InvestigationCaseService.EvidenceSnapshot;
import com.portfolio.billingreconciliation.service.LedgerEvidence.Reference;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class CaseEvidenceProjectionTest {
    private static final OffsetDateTime TIME = OffsetDateTime.parse("2025-01-02T00:00:00Z");
    private static final UUID CASE_ID = UUID.fromString("88379f64-1eca-496e-b778-7b903d693c77");

    @Test
    void emptyEvidenceKeepsAnUntimedDerivedFindingWithoutInventingFinancialEvents() {
        var projection = fixture(List.of(), null);
        var graph = projection.graph(CASE_ID);
        assertThat(graph.nodes()).singleElement().satisfies(node -> {
            assertThat(node.id()).isEqualTo("EXCEPTION:7");
            assertThat(node.timestamp()).isNull();
        });
        assertThat(graph.edges()).isEmpty();
        assertThat(projection.timeline(CASE_ID, 0, 50).items()).singleElement().satisfies(event -> {
            assertThat(event.provenance()).isEqualTo("DERIVED");
            assertThat(event.timestamp()).isNull();
            assertThat(event.stateAfter()).isNull();
        });
    }

    @Test
    void tiedInstantsAndMissingTimesDoNotDistortSeparateCurrencyTotals() {
        var projection = fixture(List.of(
                new Reference("ORDER", 1L, "O1", new BigDecimal("1.30"), "USD", TIME),
                new Reference("PAYMENT", 2L, "P2", new BigDecimal("0.30"), "USD", TIME, "O1", null),
                new Reference("PAYMENT", 1L, "P1", new BigDecimal("0.10"), "USD", TIME.withOffsetSameInstant(
                        java.time.ZoneOffset.ofHours(1)), "O1", null),
                new Reference("REFUND", 1L, "R1", new BigDecimal("0.20"), "USD", TIME.plusMinutes(1), "O1", "P1"),
                new Reference("PAYMENT", 3L, "P3", new BigDecimal("0.75"), "EUR", TIME.plusMinutes(2)),
                new Reference("REFUND", 2L, "NO-TIME", new BigDecimal("3.00"), "EUR", null)),
                TIME.plusMinutes(3));
        var all = projection.timeline(CASE_ID, 0, 100);
        assertThat(all.items()).extracting(CaseEvidenceProjection.Event::id).containsExactly(
                "observed:ORDER:1", "observed:PAYMENT:1", "observed:PAYMENT:2", "observed:REFUND:1",
                "observed:PAYMENT:3", "observed:EXCEPTION:7", "observed:REFUND:2");
        assertThat(all.items().get(5).stateAfter()).containsExactly(
                new CaseEvidenceProjection.CurrencyState("EUR", "0", "0.75", "0", "0", "0.75"),
                new CaseEvidenceProjection.CurrencyState("USD", "1.30", "0.40", "0.20", "0", "0.20"));
        assertThat(all.items().getLast().timestamp()).isNull();
        assertThat(all.items().getLast().change()).isNull();
        assertThat(all.items().getLast().stateAfter()).isNull();
        assertThat(all.coverage().unreplayableEvidence()).isEqualTo(1);
        assertThat(projection.timeline(CASE_ID, 1, 3).items()).isEqualTo(all.items().subList(3, 6));
    }

    @Test
    void ambiguousOrLegacyParentLinksAreOmittedAndGraphIsBounded() throws Exception {
        var legacy = new ObjectMapper().readValue("""
                {"kind":"REFUND","recordId":400,"identifier":"R","amount":1,"currency":"USD","occurredAt":null}
                """, Reference.class);
        assertThat(legacy.paymentIdentifier()).isNull();
        var ambiguous = fixture(List.of(legacy,
                new Reference("PAYMENT", 1L, "P", BigDecimal.ONE, "USD", TIME),
                new Reference("PAYMENT", 2L, "P", BigDecimal.ONE, "USD", TIME),
                new Reference("REFUND", 3L, "R2", BigDecimal.ONE, "USD", TIME, null, "P")), TIME);
        assertThat(ambiguous.graph(CASE_ID).edges()).extracting(CaseEvidenceProjection.Edge::type)
                .containsOnly("EXCEPTION_EVIDENCE");

        var many = fixture(IntStream.rangeClosed(1, 201)
                .mapToObj(i -> new Reference("ORDER", (long) i, "O" + i, BigDecimal.ONE, "USD", TIME))
                .toList(), TIME);
        assertThat(many.graph(CASE_ID).nodes()).hasSize(201);
        assertThat(many.graph(CASE_ID).coverage().omittedEvidence()).isEqualTo(1);
        assertThat(many.timeline(CASE_ID, 0, 100).totalElements()).isEqualTo(201);
    }

    private CaseEvidenceProjection fixture(List<Reference> references, OffsetDateTime finishedAt) {
        var cases = mock(InvestigationCaseService.class);
        var audit = mock(AuditLogRepository.class);
        when(cases.evidenceSnapshot(CASE_ID)).thenReturn(new EvidenceSnapshot(CASE_ID, null, 5L, 7L,
                ReconciliationStatus.REFUND_MISMATCH, "Refund mismatch", BigDecimal.ONE, "USD",
                finishedAt, null, references));
        when(audit.findCaseEvents(anyString(), anyString(), anyString(), anyString(), any())).thenReturn(List.of());
        return new CaseEvidenceProjection(cases, audit);
    }
}
