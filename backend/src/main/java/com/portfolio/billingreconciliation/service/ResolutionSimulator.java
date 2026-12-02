package com.portfolio.billingreconciliation.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.domain.*;
import com.portfolio.billingreconciliation.repository.*;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ResolutionSimulator {
    public record State(String currency, BigDecimal ordered, BigDecimal paid, BigDecimal refunded,
            BigDecimal settled, BigDecimal netCaptured, ReconciliationStatus classification) {}
    public record Reversal(String kind, long sourceRow, String evidenceId, BigDecimal amount, String currency) {}
    public record Proposal(UUID caseId, String action, String version, boolean supported, String validation,
            List<String> evidenceIds, List<Reversal> postings, State before, State after) {}

    private record Ledger(List<OrderEntity> orders, List<PaymentEntity> payments, List<RefundEntity> refunds,
            List<ProviderSettlementEntity> settlements) {
        Ledger reverse(List<Reversal> postings) {
            var ids = postings.stream().map(Reversal::evidenceId).toList();
            return new Ledger(orders, payments.stream().filter(p -> !ids.contains("PAYMENT:" + p.getId())).toList(),
                    refunds.stream().filter(r -> !ids.contains("REFUND:" + r.getId())).toList(),
                    settlements.stream().filter(s -> !ids.contains("SETTLEMENT:" + s.getId())).toList());
        }
    }

    private final InvestigationCaseRepository cases;
    private final InvestigationCaseService investigations;
    private final OrderRepository orders;
    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final ProviderSettlementRepository settlements;
    private final AppLockRepository locks;
    private final ReconciliationEngine engine;
    private final ObjectMapper json;

    ResolutionSimulator(InvestigationCaseRepository cases, InvestigationCaseService investigations, OrderRepository orders,
            PaymentRepository payments, RefundRepository refunds, ProviderSettlementRepository settlements,
            AppLockRepository locks, ReconciliationEngine engine, ObjectMapper json) {
        this.cases = cases;
        this.investigations = investigations;
        this.orders = orders;
        this.payments = payments;
        this.refunds = refunds;
        this.settlements = settlements;
        this.locks = locks;
        this.engine = engine;
        this.json = json;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Proposal simulate(UUID caseId) {
        return evaluate(cases.findById(caseId).orElseThrow(() -> new ResourceNotFoundException("Unknown case.")));
    }

    Proposal evaluate(InvestigationCaseEntity item) {
        var source = item.getSource();
        var snapshot = investigations.evidence(item.getId());
        var ids = snapshot.stream().map(LedgerEvidence.Reference::evidenceId).toList();
        if (WorkspaceContext.LEGACY.equals(WorkspaceContext.schema()) || item.getScenarioId() == null) {
            return unavailable(item, ids, null, "Corrections require a generated scenario in a synthetic workspace.");
        }
        if (item.getVerifiedResolutionId() != null || source.getOperationalStatus() == OperationalStatus.WAIVED
                || source.getOperationalStatus() == OperationalStatus.RESOLVED) {
            return unavailable(item, ids, null, "This case is closed.");
        }
        var prefix = ScenarioExecutionEntity.prefix(item.getScenarioId());
        var ledger = load(item);
        var observed = new LedgerEvidence(ledger.orders(), ledger.payments(), ledger.refunds(), ledger.settlements())
                .forResult(source);
        if (ledger.orders().size() != 1 || !source.getOrderId().equals(prefix + "O")
                || !Objects.equals(ledger.orders().getFirst().getExpectedSettlementDate(), source.getExpectedSettlementDate())
                || !observed.equals(snapshot) || observed.stream().anyMatch(r -> !r.currency().equals(source.getCurrency()))
                || observed.size() != ledger.orders().size() + ledger.payments().size() + ledger.refunds().size()
                        + ledger.settlements().size()) {
            return unavailable(item, ids, null, "Current ledger rows or links differ from the captured evidence.");
        }
        var before = state(ledger, source);
        if (before == null || before.classification() != source.getStatus()) {
            return unavailable(item, ids, before, "The original finding cannot be reproduced.");
        }
        String action;
        List<String> targets;
        String assumption;
        switch (source.getStatus()) {
            case DUPLICATE_PAYMENT -> {
                if (!pairedCaptures(ledger, prefix, 2) || !ledger.refunds().isEmpty()) {
                    return unavailable(item, ids, before, "Two individually settled full captures without refunds are required.");
                }
                action = "REVERSE_DUPLICATE_CAPTURE";
                targets = List.of(prefix + "P2", prefix + "S2");
                assumption = "Fully reverse the scenario's second capture and its matching settlement in the synthetic ledger.";
            }
            case REFUND_MISMATCH -> {
                if (!pairedCaptures(ledger, prefix, 1) || ledger.refunds().size() != 2
                        || ledger.refunds().stream().anyMatch(r -> !source.getOrderId().equals(r.getOrderId())
                                || !(prefix + "P1").equals(r.getPaymentId()) || r.getAmount().compareTo(before.ordered()) != 0)
                        || ledger.refunds().stream().noneMatch(r -> (prefix + "R1").equals(r.getRefundId()))) {
                    return unavailable(item, ids, before, "Two full refunds against the same settled capture are required.");
                }
                action = "REVERSE_DUPLICATE_REFUND";
                targets = List.of(prefix + "R2");
                assumption = "Fully reverse the scenario's second full refund in the synthetic ledger.";
            }
            default -> {
                return unavailable(item, ids, before, "An actual timely settlement is required. A new late posting cannot cure the delay.");
            }
        }
        var postings = observed.stream().filter(r -> targets.contains(r.identifier()))
                .map(r -> new Reversal(r.kind(), r.recordId(), r.evidenceId(), r.amount().negate(), r.currency())).toList();
        if (postings.size() != targets.size() || postings.stream().anyMatch(p -> p.amount().signum() >= 0
                || p.amount().negate().compareTo(before.ordered()) != 0)) {
            return unavailable(item, ids, before, "The required full-amount synthetic postings cannot be identified.");
        }
        var after = state(ledger.reverse(postings), source);
        if (after == null || after.classification() != ReconciliationStatus.MATCHED) {
            return unavailable(item, ids, before, "The proposed postings do not yield a matched order.");
        }
        long revision = locks.findById(AppLockService.LEDGER_PROMOTION).orElseThrow().getLedgerRevision();
        var version = digest(List.of("synthetic-full-reversal-v1", item.getId(), item.getScenarioId(), revision,
                item.getEvidence(), source.getUpdatedAt().toInstant(), source.getRun().getConfigHash(),
                action, assumption, postings, before, after));
        return new Proposal(item.getId(), action, version, true, assumption, ids, postings, before, after);
    }

    // Classification by capture count or refund total alone does not prove which settlement can be reversed.
    private boolean pairedCaptures(Ledger ledger, String prefix, int expected) {
        if (ledger.payments().size() != expected || ledger.settlements().size() != expected) return false;
        var amount = ledger.orders().getFirst().getAmount();
        for (int i = 1; i <= expected; i++) {
            String payment = prefix + "P" + i;
            String settlement = prefix + "S" + i;
            boolean captureExists = ledger.payments().stream().anyMatch(p -> payment.equals(p.getPaymentId())
                    && settlement.equals(p.getSettlementId()) && "ScenarioLab".equals(p.getProvider())
                    && amount.compareTo(p.getAmount()) == 0);
            boolean settlementExists = ledger.settlements().stream().anyMatch(s -> settlement.equals(s.getSettlementId())
                    && payment.equals(s.getPaymentId()) && "ScenarioLab".equals(s.getProvider())
                    && amount.compareTo(s.getAmount()) == 0);
            if (!captureExists || !settlementExists) return false;
        }
        return true;
    }

    State persistedState(InvestigationCaseEntity item) {
        return state(load(item), item.getSource());
    }

    private Ledger load(InvestigationCaseEntity item) {
        String orderId = item.getSource().getOrderId();
        var order = orders.findByOrderId(orderId).stream().toList();
        var captures = payments.effectiveForCase(orderId);
        // Always include the two possible fixture identifiers, even if a payment has disappeared.
        String prefix = ScenarioExecutionEntity.prefix(item.getScenarioId());
        var paymentIds = new HashSet<>(List.of(prefix + "P1", prefix + "P2"));
        captures.forEach(p -> paymentIds.add(p.getPaymentId()));
        var linked = List.copyOf(paymentIds);
        return new Ledger(order, captures, refunds.effectiveForCase(orderId, linked), settlements.effectiveForCase(linked));
    }

    private State state(Ledger data, ReconciliationResultEntity source) {
        var rules = new ReconciliationRuleConfig(source.getRun().getSettlementGraceDays(), source.getRun().getRefundToleranceAmount());
        var findings = engine.reconcile(data.orders(), data.payments(), data.refunds(), data.settlements(), rules);
        if (findings.size() != 1 || data.orders().size() != 1) return null;
        var paid = total(data.payments(), PaymentEntity::getAmount);
        var refunded = total(data.refunds(), RefundEntity::getAmount);
        return new State(source.getCurrency(), data.orders().getFirst().getAmount(), paid, refunded,
                total(data.settlements(), ProviderSettlementEntity::getAmount), paid.subtract(refunded), findings.getFirst().status());
    }

    private static <T> BigDecimal total(List<T> rows, Function<T, BigDecimal> amount) {
        return rows.stream().map(amount).reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
    }

    private Proposal unavailable(InvestigationCaseEntity item, List<String> ids, State before, String why) {
        return new Proposal(item.getId(), null, null, false, why, ids, List.of(), before, null);
    }

    private String digest(Object input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(input).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | JsonProcessingException ex) {
            throw new IllegalStateException("Cannot version the proposal.", ex);
        }
    }
}
