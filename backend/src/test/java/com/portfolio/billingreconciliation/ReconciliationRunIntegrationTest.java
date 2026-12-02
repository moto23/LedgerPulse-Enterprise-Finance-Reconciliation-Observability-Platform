package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import com.portfolio.billingreconciliation.domain.OrderEntity;
import com.portfolio.billingreconciliation.domain.PaymentEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.domain.RefundEntity;
import com.portfolio.billingreconciliation.repository.OrderRepository;
import com.portfolio.billingreconciliation.repository.PaymentRepository;
import com.portfolio.billingreconciliation.repository.ReconciliationResultRepository;
import com.portfolio.billingreconciliation.repository.RefundRepository;
import com.portfolio.billingreconciliation.service.ReconciliationService;
import com.portfolio.billingreconciliation.web.dto.ReconciliationRunResponse;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(properties = "spring.datasource.url=${ledgerpulse.reconciliation-test-url:"
        + "jdbc:h2:mem:ledger_reconciliation_fixture;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH}")
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ReconciliationRunIntegrationTest {
    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private ReconciliationResultRepository resultRepository;

    @Autowired
    private ReconciliationService reconciliationService;

    @Test
    void runsReconciliationAndPersistsExpectedStatuses() {
        orderRepository.save(order("ORD-MATCH", "50.00"));
        orderRepository.save(order("ORD-DUP", "60.00"));
        orderRepository.save(order("ORD-AMOUNT", "70.00"));
        orderRepository.save(order("ORD-MISSING", "80.00"));
        orderRepository.save(order("ORD-REFUND", "90.00"));

        paymentRepository.save(payment("PAY-MATCH", "ORD-MATCH", "50.00"));
        paymentRepository.save(payment("PAY-DUP-1", "ORD-DUP", "60.00"));
        paymentRepository.save(payment("PAY-DUP-2", "ORD-DUP", "60.00"));
        paymentRepository.save(payment("PAY-AMOUNT", "ORD-AMOUNT", "65.00"));
        paymentRepository.save(payment("PAY-REFUND", "ORD-REFUND", "90.00"));
        paymentRepository.save(payment("PAY-ORPHAN", "ORD-UNKNOWN", "35.00"));
        refundRepository.save(refund("REF-BAD", "ORD-REFUND", "PAY-REFUND", "95.00"));

        ReconciliationRunResponse run = reconciliationService.runReconciliation();

        assertThat(run.totalOrders()).isEqualTo(5);
        assertThat(run.totalPayments()).isEqualTo(6);
        assertThat(run.matchedCount()).isEqualTo(1);
        assertThat(run.exceptionCount()).isEqualTo(5);
        assertThat(run.resultCount()).isEqualTo(6);
        assertThat(run.durationMs()).isNotNull();
        assertThat(run.ruleVersion()).isEqualTo("2026.06");
        assertThat(run.datasetSnapshot()).contains("ORDERS");
        assertThat(run.configHash()).hasSize(64);
        assertThat(resultRepository.countByRunIdAndStatus(run.id(), ReconciliationStatus.MATCHED)).isEqualTo(1);
        assertThat(resultRepository.countByRunIdAndStatus(run.id(), ReconciliationStatus.DUPLICATE_PAYMENT)).isEqualTo(1);
        assertThat(resultRepository.countByRunIdAndStatus(run.id(), ReconciliationStatus.AMOUNT_MISMATCH)).isEqualTo(1);
        assertThat(resultRepository.countByRunIdAndStatus(run.id(), ReconciliationStatus.UNMATCHED_ORDER)).isEqualTo(1);
        assertThat(resultRepository.countByRunIdAndStatus(run.id(), ReconciliationStatus.REFUND_MISMATCH)).isEqualTo(1);
        assertThat(resultRepository.countByRunIdAndStatus(run.id(), ReconciliationStatus.ORPHAN_PAYMENT)).isEqualTo(1);
    }

    private OrderEntity order(String orderId, String amount) {
        OrderEntity order = new OrderEntity();
        order.setOrderId(orderId);
        order.setCustomerId("CUS-" + orderId);
        order.setOrderCreatedAt(OffsetDateTime.parse("2026-01-01T10:00:00Z"));
        order.setAmount(new BigDecimal(amount));
        order.setCurrency("USD");
        order.setExpectedSettlementDate(LocalDate.now().plusDays(2));
        return order;
    }

    private PaymentEntity payment(String paymentId, String orderId, String amount) {
        PaymentEntity payment = new PaymentEntity();
        payment.setPaymentId(paymentId);
        payment.setOrderId(orderId);
        payment.setProvider("ProviderOne");
        payment.setPaidAt(OffsetDateTime.parse("2026-01-01T10:01:00Z"));
        payment.setAmount(new BigDecimal(amount));
        payment.setCurrency("USD");
        payment.setSettlementId("SET-" + paymentId);
        return payment;
    }

    private RefundEntity refund(String refundId, String orderId, String paymentId, String amount) {
        RefundEntity refund = new RefundEntity();
        refund.setRefundId(refundId);
        refund.setOrderId(orderId);
        refund.setPaymentId(paymentId);
        refund.setRefundedAt(OffsetDateTime.parse("2026-01-02T10:01:00Z"));
        refund.setAmount(new BigDecimal(amount));
        refund.setCurrency("USD");
        return refund;
    }
}
