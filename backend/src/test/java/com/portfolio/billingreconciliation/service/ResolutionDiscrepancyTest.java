package com.portfolio.billingreconciliation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static com.portfolio.billingreconciliation.domain.ReconciliationStatus.*;

import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.service.ResolutionSimulator.Proposal;
import com.portfolio.billingreconciliation.service.ResolutionSimulator.State;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ResolutionDiscrepancyTest {
    @Test
    void preservesPrecisionAndMeasuresOnlyTheDuplicateCaptureExposure() {
        var result = measure("REVERSE_DUPLICATE_CAPTURE",
                state("USD", "9007199254740993.01", "9007199254740993.135", "0", DUPLICATE_PAYMENT),
                state("USD", "9007199254740993.01", "9007199254740993.01", "0", MATCHED));
        assertThat(result.currentAmount()).isEqualByComparingTo("0.13");
        assertThat(result.projectedAmount()).isEqualByComparingTo("0.00");
        assertThat(result.absoluteReduction()).isEqualByComparingTo("0.13");
        assertThat(result.percentageReduction()).isEqualByComparingTo("100.00");
    }

    @Test
    void keepsCurrenciesSeparateAndReportsWorseningAsNegativeReduction() {
        var before = state("EUR", "70.00", "70.00", "90.00", REFUND_MISMATCH);
        var worse = state("EUR", "70.00", "70.00", "100.01", REFUND_MISMATCH);
        var result = measure("REVERSE_DUPLICATE_REFUND", before, worse);
        assertThat(result.currency()).isEqualTo("EUR");
        assertThat(result.currentAmount()).isEqualByComparingTo("20.00");
        assertThat(result.projectedAmount()).isEqualByComparingTo("30.01");
        assertThat(result.absoluteReduction()).isEqualByComparingTo("-10.01");
        assertThat(result.percentageReduction()).isEqualByComparingTo("-50.05");
        assertThat(measure("REVERSE_DUPLICATE_REFUND", before,
                state("USD", "70.00", "70.00", "70.00", MATCHED)).status()).isEqualTo("UNAVAILABLE");
    }

    @Test
    void zeroDenominatorLeavesPercentUndefinedAndDoesNotResolveByAmount() {
        var before = state("USD", "20", "20", "0", DUPLICATE_PAYMENT);
        var after = state("USD", "20", "23", "0", DUPLICATE_PAYMENT);
        var result = measure("REVERSE_DUPLICATE_CAPTURE", before, after);
        assertThat(result.currentAmount()).isEqualByComparingTo("0");
        assertThat(result.absoluteReduction()).isEqualByComparingTo("-3");
        assertThat(result.percentageReduction()).isNull();
    }

    @Test
    void refusesTimingUnsupportedAndIncomparableFindings() {
        var before = state("USD", "20", "20", "0", SETTLEMENT_DELAYED);
        assertThat(measure(null, before, null).status()).isEqualTo("NOT_APPLICABLE");
        assertThat(measure(null, null, null).status()).isEqualTo("UNAVAILABLE");
        assertThat(measure("REVERSE_DUPLICATE_CAPTURE", state("USD", "20", "40", "0", DUPLICATE_PAYMENT),
                before).status()).isEqualTo("UNAVAILABLE");
    }

    private ResolutionDiscrepancy measure(String action, State before, State after) {
        return ResolutionDiscrepancy.from(new Proposal(UUID.randomUUID(), action, null, after != null,
                "", List.of(), List.of(), before, after));
    }

    private State state(String currency, String ordered, String paid, String refunded, ReconciliationStatus status) {
        return new State(currency, new BigDecimal(ordered), new BigDecimal(paid), new BigDecimal(refunded),
                BigDecimal.ZERO, BigDecimal.ZERO, status);
    }
}
