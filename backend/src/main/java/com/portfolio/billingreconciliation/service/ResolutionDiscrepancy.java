package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.service.ResolutionSimulator.Proposal;
import com.portfolio.billingreconciliation.service.ResolutionSimulator.State;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.function.Function;

/** Read-only presentation of the rule amounts in an existing simulation or immutable proposal. */
public record ResolutionDiscrepancy(String status, String currency, String basis, BigDecimal currentAmount,
        BigDecimal projectedAmount, BigDecimal absoluteReduction, BigDecimal percentageReduction, String limitation) {

    public static ResolutionDiscrepancy from(Proposal proposal) {
        State before = proposal.before();
        State after = proposal.after();
        if (before != null && before.classification() == ReconciliationStatus.SETTLEMENT_DELAYED) {
            return unavailable("NOT_APPLICABLE", "Settlement timing is assessed against the due date and grace period.");
        }
        if (!proposal.supported() || before == null || after == null || before.currency() == null
                || before.currency().isBlank() || !before.currency().equals(after.currency())) {
            return unavailable("UNAVAILABLE", "A comparable, single-currency supported proposal is required.");
        }
        if (proposal.action() == null || (after.classification() != ReconciliationStatus.MATCHED
                && after.classification() != before.classification())) {
            return unavailable("UNAVAILABLE", "Different reconciliation findings cannot be compared as one amount.");
        }
        return switch (proposal.action()) {
            case "REVERSE_DUPLICATE_CAPTURE" -> compare(before, after, ReconciliationStatus.DUPLICATE_PAYMENT,
                    "CAPTURED_MINUS_ORDERED",
                    row -> ReconciliationEngine.difference(row.paid(), row.ordered()).abs());
            case "REVERSE_DUPLICATE_REFUND" -> compare(before, after, ReconciliationStatus.REFUND_MISMATCH,
                    "REFUNDED_ABOVE_CAPTURED",
                    row -> ReconciliationEngine.difference(ReconciliationEngine.money(row.refunded()), row.paid()).max(BigDecimal.ZERO));
            default -> unavailable("UNAVAILABLE", "No comparable monetary rule is defined for this action.");
        };
    }

    private static ResolutionDiscrepancy compare(State before, State after, ReconciliationStatus expected,
            String basis, Function<State, BigDecimal> amount) {
        if (before.classification() != expected) {
            return unavailable("UNAVAILABLE", "The original classification does not match the measurement basis.");
        }
        var current = ReconciliationEngine.money(amount.apply(before));
        var projected = ReconciliationEngine.money(amount.apply(after));
        var reduction = current.subtract(projected);
        var percentage = current.signum() == 0 ? null
                : reduction.movePointRight(2).divide(current, 2, RoundingMode.HALF_UP);
        return new ResolutionDiscrepancy("AVAILABLE", before.currency(), basis, current, projected, reduction, percentage,
                percentage == null ? "Percentage reduction is undefined for a zero starting amount." : null);
    }

    private static ResolutionDiscrepancy unavailable(String status, String limitation) {
        return new ResolutionDiscrepancy(status, null, null, null, null, null, null, limitation);
    }
}
