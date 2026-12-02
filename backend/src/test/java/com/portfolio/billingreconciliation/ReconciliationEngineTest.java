package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import com.portfolio.billingreconciliation.domain.OrderEntity;
import com.portfolio.billingreconciliation.domain.PaymentEntity;
import com.portfolio.billingreconciliation.domain.ProviderSettlementEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.domain.RefundEntity;
import com.portfolio.billingreconciliation.service.ReconciliationEngine;
import com.portfolio.billingreconciliation.service.ReconciliationResultDraft;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReconciliationEngineTest {
    private final ReconciliationEngine engine = new ReconciliationEngine();

    @Test
    void detectsDuplicatePaymentForOneOrder() {
        OrderEntity order = order("ORD-1", "100.00", "USD");
        PaymentEntity first = payment("PAY-1", "ORD-1", "100.00", "USD");
        PaymentEntity second = payment("PAY-2", "ORD-1", "100.00", "USD");

        var earlier = settlement(first, "2026-01-02T10:01:00Z");
        var latest = settlement(second, "2026-01-03T10:01:00+02:00");
        var unrelated = settlement(payment("PAY-OTHER", "ORD-OTHER", "100.00", "USD"), "2026-01-04T10:01:00Z");
        List<ReconciliationResultDraft> results =
                engine.reconcile(List.of(order), List.of(first, second), List.of(), List.of(unrelated, latest, earlier));

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().status()).isEqualTo(ReconciliationStatus.DUPLICATE_PAYMENT);
        assertThat(results.getFirst().mismatchAmount()).isEqualByComparingTo("100.00");
        assertThat(results.getFirst().actualSettlementAt()).isEqualTo(latest.getSettledAt());
    }

    @Test
    void detectsAmountMismatch() {
        OrderEntity order = order("ORD-2", "125.00", "USD");
        PaymentEntity payment = payment("PAY-3", "ORD-2", "120.00", "USD");

        List<ReconciliationResultDraft> results =
                engine.reconcile(List.of(order), List.of(payment), List.of(), List.of());

        assertThat(results.getFirst().status()).isEqualTo(ReconciliationStatus.AMOUNT_MISMATCH);
        assertThat(results.getFirst().mismatchAmount()).isEqualByComparingTo("-5.00");
    }

    @Test
    void detectsMissingPaymentForOrder() {
        OrderEntity order = order("ORD-3", "75.00", "USD");

        List<ReconciliationResultDraft> results =
                engine.reconcile(List.of(order), List.of(), List.of(), List.of());

        assertThat(results.getFirst().status()).isEqualTo(ReconciliationStatus.UNMATCHED_ORDER);
        assertThat(results.getFirst().paymentId()).isNull();
    }

    @Test
    void detectsRefundMismatchWhenRefundExceedsPayment() {
        OrderEntity order = order("ORD-4", "80.00", "USD");
        PaymentEntity payment = payment("PAY-4", "ORD-4", "80.00", "USD");
        RefundEntity refund = refund("REF-1", "ORD-4", "PAY-4", "95.00", "USD");

        List<ReconciliationResultDraft> results =
                engine.reconcile(List.of(order), List.of(payment), List.of(refund), List.of());

        assertThat(results.getFirst().status()).isEqualTo(ReconciliationStatus.REFUND_MISMATCH);
        assertThat(results.getFirst().mismatchAmount()).isEqualByComparingTo("15.00");
    }

    @Test
    void detectsOrphanPaymentWithoutMatchingOrder() {
        PaymentEntity payment = payment("PAY-ORPHAN", "ORD-MISSING", "42.00", "USD");

        List<ReconciliationResultDraft> results =
                engine.reconcile(List.of(), List.of(payment), List.of(), List.of());

        assertThat(results.getFirst().status()).isEqualTo(ReconciliationStatus.ORPHAN_PAYMENT);
    }

    private OrderEntity order(String orderId, String amount, String currency) {
        OrderEntity order = new OrderEntity();
        order.setOrderId(orderId);
        order.setCustomerId("CUS-" + orderId);
        order.setOrderCreatedAt(OffsetDateTime.parse("2026-01-01T10:00:00Z"));
        order.setAmount(new BigDecimal(amount));
        order.setCurrency(currency);
        order.setExpectedSettlementDate(LocalDate.now().plusDays(2));
        return order;
    }

    private PaymentEntity payment(String paymentId, String orderId, String amount, String currency) {
        PaymentEntity payment = new PaymentEntity();
        payment.setPaymentId(paymentId);
        payment.setOrderId(orderId);
        payment.setProvider("ProviderOne");
        payment.setPaidAt(OffsetDateTime.parse("2026-01-01T10:01:00Z"));
        payment.setAmount(new BigDecimal(amount));
        payment.setCurrency(currency);
        payment.setSettlementId("SET-" + paymentId);
        return payment;
    }

    private RefundEntity refund(String refundId, String orderId, String paymentId, String amount, String currency) {
        RefundEntity refund = new RefundEntity();
        refund.setRefundId(refundId);
        refund.setOrderId(orderId);
        refund.setPaymentId(paymentId);
        refund.setRefundedAt(OffsetDateTime.parse("2026-01-02T10:01:00Z"));
        refund.setAmount(new BigDecimal(amount));
        refund.setCurrency(currency);
        return refund;
    }

    private ProviderSettlementEntity settlement(PaymentEntity payment, String settledAt) {
        var item = new ProviderSettlementEntity();
        item.setPaymentId(payment.getPaymentId());
        item.setSettledAt(OffsetDateTime.parse(settledAt));
        return item;
    }
}
