package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import com.portfolio.billingreconciliation.domain.OrderEntity;
import com.portfolio.billingreconciliation.domain.PaymentEntity;
import com.portfolio.billingreconciliation.domain.ProviderSettlementEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.domain.RefundEntity;
import com.portfolio.billingreconciliation.service.ReconciliationEngine;
import com.portfolio.billingreconciliation.service.ReconciliationRuleConfig;
import com.portfolio.billingreconciliation.service.ReconciliationResultDraft;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Provide;
import net.jqwik.api.Property;
import org.junit.jupiter.api.Test;

class ReconciliationEnginePropertyTest {
    private final ReconciliationEngine engine = new ReconciliationEngine();

    @Property
    void duplicatePaymentsAlwaysProduceDuplicatePaymentStatus(@ForAll("positiveMoney") BigDecimal orderAmount) {
        OrderEntity order = order("ORD-PROP-DUP", orderAmount);
        PaymentEntity first = payment("PAY-PROP-1", order.getOrderId(), orderAmount);
        PaymentEntity second = payment("PAY-PROP-2", order.getOrderId(), orderAmount);

        List<ReconciliationResultDraft> results =
                engine.reconcile(List.of(order), List.of(first, second), List.of(), List.of());

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().status()).isEqualTo(ReconciliationStatus.DUPLICATE_PAYMENT);
        assertThat(results.getFirst().mismatchAmount()).isEqualByComparingTo(orderAmount);
    }

    @Property
    void exactOrderAndPaymentWithoutRefundsMatches(@ForAll("positiveMoney") BigDecimal amount) {
        OrderEntity order = order("ORD-PROP-MATCH", amount);
        PaymentEntity payment = payment("PAY-PROP-MATCH", order.getOrderId(), amount);

        List<ReconciliationResultDraft> results =
                engine.reconcile(List.of(order), List.of(payment), List.of(), List.of());

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().status()).isEqualTo(ReconciliationStatus.MATCHED);
        assertThat(results.getFirst().mismatchAmount()).isEqualByComparingTo("0.00");
    }

    @Property
    void refundsAboveCapturedPaymentAlwaysProduceRefundMismatch(
            @ForAll("positiveMoney") BigDecimal paymentAmount,
            @ForAll("positiveMoney") BigDecimal extraRefundAmount) {
        BigDecimal refundAmount = paymentAmount.add(extraRefundAmount);
        OrderEntity order = order("ORD-PROP-REFUND", paymentAmount);
        PaymentEntity payment = payment("PAY-PROP-REFUND", order.getOrderId(), paymentAmount);
        RefundEntity refund = refund("REF-PROP", order.getOrderId(), payment.getPaymentId(), refundAmount);

        List<ReconciliationResultDraft> results =
                engine.reconcile(List.of(order), List.of(payment), List.of(refund), List.of());

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().status()).isEqualTo(ReconciliationStatus.REFUND_MISMATCH);
        assertThat(results.getFirst().mismatchAmount()).isEqualByComparingTo(extraRefundAmount);
    }

    @Test
    void refundToleranceCanSuppressSmallOverRefundMismatch() {
        OrderEntity order = order("ORD-TOLERANCE", new BigDecimal("100.00"));
        PaymentEntity payment = payment("PAY-TOLERANCE", order.getOrderId(), new BigDecimal("100.00"));
        RefundEntity refund = refund("REF-TOLERANCE", order.getOrderId(), payment.getPaymentId(), new BigDecimal("100.03"));

        List<ReconciliationResultDraft> results = engine.reconcile(
                List.of(order),
                List.of(payment),
                List.of(refund),
                List.of(),
                new ReconciliationRuleConfig(0, new BigDecimal("0.05")));

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().status()).isEqualTo(ReconciliationStatus.MATCHED);
    }

    @Test
    void settlementGraceDaysCanSuppressShortSettlementDelay() {
        OrderEntity order = order("ORD-GRACE", new BigDecimal("100.00"));
        order.setExpectedSettlementDate(LocalDate.parse("2026-01-02"));
        PaymentEntity payment = payment("PAY-GRACE", order.getOrderId(), new BigDecimal("100.00"));
        ProviderSettlementEntity settlement = settlement(
                "SET-GRACE",
                payment.getPaymentId(),
                OffsetDateTime.parse("2026-01-04T10:00:00Z"),
                new BigDecimal("100.00"));

        List<ReconciliationResultDraft> results = engine.reconcile(
                List.of(order),
                List.of(payment),
                List.of(),
                List.of(settlement),
                new ReconciliationRuleConfig(2, BigDecimal.ZERO.setScale(2)));

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().status()).isEqualTo(ReconciliationStatus.MATCHED);
    }

    @Provide
    Arbitrary<BigDecimal> positiveMoney() {
        return Arbitraries.integers()
                .between(1, 1_000_000)
                .map(cents -> BigDecimal.valueOf(cents, 2));
    }

    private OrderEntity order(String orderId, BigDecimal amount) {
        OrderEntity order = new OrderEntity();
        order.setOrderId(orderId);
        order.setCustomerId("CUS-" + orderId);
        order.setOrderCreatedAt(OffsetDateTime.parse("2026-01-01T10:00:00Z"));
        order.setAmount(amount);
        order.setCurrency("USD");
        order.setExpectedSettlementDate(LocalDate.now().plusDays(2));
        return order;
    }

    private PaymentEntity payment(String paymentId, String orderId, BigDecimal amount) {
        PaymentEntity payment = new PaymentEntity();
        payment.setPaymentId(paymentId);
        payment.setOrderId(orderId);
        payment.setProvider("ProviderOne");
        payment.setPaidAt(OffsetDateTime.parse("2026-01-01T10:01:00Z"));
        payment.setAmount(amount);
        payment.setCurrency("USD");
        payment.setSettlementId("SET-" + paymentId);
        return payment;
    }

    private RefundEntity refund(String refundId, String orderId, String paymentId, BigDecimal amount) {
        RefundEntity refund = new RefundEntity();
        refund.setRefundId(refundId);
        refund.setOrderId(orderId);
        refund.setPaymentId(paymentId);
        refund.setRefundedAt(OffsetDateTime.parse("2026-01-02T10:01:00Z"));
        refund.setAmount(amount);
        refund.setCurrency("USD");
        return refund;
    }

    private ProviderSettlementEntity settlement(
            String settlementId,
            String paymentId,
            OffsetDateTime settledAt,
            BigDecimal amount) {
        ProviderSettlementEntity settlement = new ProviderSettlementEntity();
        settlement.setSettlementId(settlementId);
        settlement.setPaymentId(paymentId);
        settlement.setProvider("ProviderOne");
        settlement.setSettledAt(settledAt);
        settlement.setAmount(amount);
        settlement.setCurrency("USD");
        settlement.setExpectedSettlementDate(settledAt.toLocalDate());
        return settlement;
    }
}
