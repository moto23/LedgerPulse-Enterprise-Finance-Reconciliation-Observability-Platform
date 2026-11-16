package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.domain.OrderEntity;
import com.portfolio.billingreconciliation.domain.PaymentEntity;
import com.portfolio.billingreconciliation.domain.ProviderSettlementEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.domain.RefundEntity;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class ReconciliationEngine {
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);

    public List<ReconciliationResultDraft> reconcile(
            List<OrderEntity> orders,
            List<PaymentEntity> payments,
            List<RefundEntity> refunds,
            List<ProviderSettlementEntity> settlements) {
        return reconcile(orders, payments, refunds, settlements, ReconciliationRuleConfig.defaults());
    }

    public List<ReconciliationResultDraft> reconcile(
            List<OrderEntity> orders,
            List<PaymentEntity> payments,
            List<RefundEntity> refunds,
            List<ProviderSettlementEntity> settlements,
            ReconciliationRuleConfig ruleConfig) {
        Map<String, List<PaymentEntity>> paymentsByOrderId = payments.stream()
                .filter(payment -> hasText(payment.getOrderId()))
                .collect(Collectors.groupingBy(PaymentEntity::getOrderId));
        Map<String, List<RefundEntity>> refundsByOrderId = refunds.stream()
                .filter(refund -> hasText(refund.getOrderId()))
                .collect(Collectors.groupingBy(RefundEntity::getOrderId));
        Map<String, List<ProviderSettlementEntity>> settlementsByPaymentId = settlements.stream()
                .collect(Collectors.groupingBy(ProviderSettlementEntity::getPaymentId));

        Set<String> orderIds = orders.stream().map(OrderEntity::getOrderId).collect(Collectors.toSet());
        Set<String> knownPaymentIds = payments.stream().map(PaymentEntity::getPaymentId).collect(Collectors.toSet());
        List<ReconciliationResultDraft> results = new ArrayList<>(orders.size() + 100);

        for (OrderEntity order : orders) {
            List<PaymentEntity> orderPayments = paymentsByOrderId.getOrDefault(order.getOrderId(), List.of());
            List<RefundEntity> orderRefunds = refundsByOrderId.getOrDefault(order.getOrderId(), List.of());
            results.add(reconcileOrder(order, orderPayments, orderRefunds, settlementsByPaymentId, ruleConfig));
        }

        for (PaymentEntity payment : payments) {
            if (!hasText(payment.getOrderId()) || !orderIds.contains(payment.getOrderId())) {
                results.add(orphanPayment(payment));
            }
        }

        for (RefundEntity refund : refunds) {
            boolean unknownOrder = hasText(refund.getOrderId()) && !orderIds.contains(refund.getOrderId());
            boolean unknownPayment = hasText(refund.getPaymentId()) && !knownPaymentIds.contains(refund.getPaymentId());
            if (unknownOrder || unknownPayment) {
                results.add(refundMismatchForOrphanRefund(refund, unknownOrder, unknownPayment));
            }
        }

        return results;
    }

    private ReconciliationResultDraft reconcileOrder(
            OrderEntity order,
            List<PaymentEntity> payments,
            List<RefundEntity> refunds,
            Map<String, List<ProviderSettlementEntity>> settlementsByPaymentId,
            ReconciliationRuleConfig ruleConfig) {
        if (payments.isEmpty()) {
            return new ReconciliationResultDraft(
                    ReconciliationStatus.UNMATCHED_ORDER,
                    order.getOrderId(),
                    null,
                    "No provider payment was found for this order.",
                    money(order.getAmount()),
                    ZERO,
                    refundedAmount(refunds),
                    money(order.getAmount()).negate(),
                    order.getCurrency(),
                    order.getExpectedSettlementDate(),
                    null);
        }

        if (payments.size() > 1) {
            BigDecimal paid = payments.stream().map(PaymentEntity::getAmount).reduce(ZERO, BigDecimal::add);
            String paymentIds = payments.stream().map(PaymentEntity::getPaymentId).collect(Collectors.joining(", "));
            return new ReconciliationResultDraft(
                    ReconciliationStatus.DUPLICATE_PAYMENT,
                    order.getOrderId(),
                    paymentIds,
                    "Multiple payment records were captured for one order.",
                    money(order.getAmount()),
                    money(paid),
                    refundedAmount(refunds),
                    money(paid.subtract(order.getAmount())),
                    order.getCurrency(),
                    order.getExpectedSettlementDate(),
                    latestSettlement(payments, settlementsByPaymentId));
        }

        PaymentEntity payment = payments.getFirst();
        BigDecimal refunded = refundedAmount(refunds);
        RefundProblem refundProblem = refundProblem(order, payment, refunds, refunded, ruleConfig);
        if (refundProblem != null) {
            return new ReconciliationResultDraft(
                    ReconciliationStatus.REFUND_MISMATCH,
                    order.getOrderId(),
                    payment.getPaymentId(),
                    refundProblem.reason(),
                    money(order.getAmount()),
                    money(payment.getAmount()),
                    refunded,
                    refundProblem.mismatchAmount(),
                    order.getCurrency(),
                    order.getExpectedSettlementDate(),
                    latestSettlement(List.of(payment), settlementsByPaymentId));
        }

        if (!Objects.equals(order.getCurrency(), payment.getCurrency())) {
            return new ReconciliationResultDraft(
                    ReconciliationStatus.AMOUNT_MISMATCH,
                    order.getOrderId(),
                    payment.getPaymentId(),
                    "Payment currency does not match the order currency.",
                    money(order.getAmount()),
                    money(payment.getAmount()),
                    refunded,
                    money(payment.getAmount().subtract(order.getAmount())),
                    order.getCurrency(),
                    order.getExpectedSettlementDate(),
                    latestSettlement(List.of(payment), settlementsByPaymentId));
        }

        if (order.getAmount().compareTo(payment.getAmount()) != 0) {
            return new ReconciliationResultDraft(
                    ReconciliationStatus.AMOUNT_MISMATCH,
                    order.getOrderId(),
                    payment.getPaymentId(),
                    "Payment amount does not match the order amount.",
                    money(order.getAmount()),
                    money(payment.getAmount()),
                    refunded,
                    money(payment.getAmount().subtract(order.getAmount())),
                    order.getCurrency(),
                    order.getExpectedSettlementDate(),
                    latestSettlement(List.of(payment), settlementsByPaymentId));
        }

        List<ProviderSettlementEntity> paymentSettlements =
                settlementsByPaymentId.getOrDefault(payment.getPaymentId(), List.of());
        SettlementDelay settlementDelay = settlementDelay(order, paymentSettlements, ruleConfig);
        if (settlementDelay != null) {
            return new ReconciliationResultDraft(
                    ReconciliationStatus.SETTLEMENT_DELAYED,
                    order.getOrderId(),
                    payment.getPaymentId(),
                    settlementDelay.reason(),
                    money(order.getAmount()),
                    money(payment.getAmount()),
                    refunded,
                    ZERO,
                    order.getCurrency(),
                    order.getExpectedSettlementDate(),
                    settlementDelay.actualSettlementAt());
        }

        return new ReconciliationResultDraft(
                ReconciliationStatus.MATCHED,
                order.getOrderId(),
                payment.getPaymentId(),
                "Order, payment, refund, and settlement records are aligned.",
                money(order.getAmount()),
                money(payment.getAmount()),
                refunded,
                ZERO,
                order.getCurrency(),
                order.getExpectedSettlementDate(),
                latestSettlement(List.of(payment), settlementsByPaymentId));
    }

    private ReconciliationResultDraft orphanPayment(PaymentEntity payment) {
        return new ReconciliationResultDraft(
                ReconciliationStatus.ORPHAN_PAYMENT,
                payment.getOrderId(),
                payment.getPaymentId(),
                "Provider payment references an order that does not exist in the order ledger.",
                null,
                money(payment.getAmount()),
                ZERO,
                money(payment.getAmount()),
                payment.getCurrency(),
                null,
                null);
    }

    private ReconciliationResultDraft refundMismatchForOrphanRefund(
            RefundEntity refund,
            boolean unknownOrder,
            boolean unknownPayment) {
        String reason = unknownOrder
                ? "Refund references an order that does not exist in the order ledger."
                : "Refund references a payment that does not exist in provider payments.";
        if (unknownOrder && unknownPayment) {
            reason = "Refund references both an unknown order and an unknown payment.";
        }
        return new ReconciliationResultDraft(
                ReconciliationStatus.REFUND_MISMATCH,
                refund.getOrderId(),
                refund.getPaymentId(),
                reason,
                null,
                null,
                money(refund.getAmount()),
                money(refund.getAmount()),
                refund.getCurrency(),
                null,
                null);
    }

    private RefundProblem refundProblem(
            OrderEntity order,
            PaymentEntity payment,
            List<RefundEntity> refunds,
            BigDecimal refundedAmount,
            ReconciliationRuleConfig ruleConfig) {
        if (refunds.isEmpty()) {
            return null;
        }

        boolean paymentMismatch = refunds.stream()
                .anyMatch(refund -> hasText(refund.getPaymentId())
                        && !refund.getPaymentId().equals(payment.getPaymentId()));
        if (paymentMismatch) {
            return new RefundProblem("Refund references a payment outside the matched order payment.", refundedAmount);
        }

        boolean currencyMismatch = refunds.stream()
                .anyMatch(refund -> !Objects.equals(order.getCurrency(), refund.getCurrency()));
        if (currencyMismatch) {
            return new RefundProblem("Refund currency does not match the order currency.", refundedAmount);
        }

        BigDecimal excessRefund = refundedAmount.subtract(payment.getAmount());
        if (excessRefund.compareTo(ruleConfig.refundToleranceAmount()) > 0) {
            return new RefundProblem("Refund amount exceeds the captured payment amount.", money(excessRefund));
        }

        return null;
    }

    private SettlementDelay settlementDelay(
            OrderEntity order,
            List<ProviderSettlementEntity> settlements,
            ReconciliationRuleConfig ruleConfig) {
        LocalDate allowedSettlementDate = order.getExpectedSettlementDate().plusDays(ruleConfig.settlementGraceDays());
        if (settlements.isEmpty()) {
            if (allowedSettlementDate.isBefore(LocalDate.now())) {
                return new SettlementDelay("No provider settlement was received by the expected settlement date.", null);
            }
            return null;
        }

        ProviderSettlementEntity latest = settlements.stream()
                .max(Comparator.comparing(ProviderSettlementEntity::getSettledAt))
                .orElseThrow();
        if (latest.getSettledAt().toLocalDate().isAfter(allowedSettlementDate)) {
            return new SettlementDelay("Provider settlement arrived after the expected settlement date.", latest.getSettledAt());
        }
        return null;
    }

    private OffsetDateTime latestSettlement(
            List<PaymentEntity> payments,
            Map<String, List<ProviderSettlementEntity>> settlementsByPaymentId) {
        Set<String> paymentIds = payments.stream().map(PaymentEntity::getPaymentId).collect(Collectors.toCollection(HashSet::new));
        return settlementsByPaymentId.entrySet().stream()
                .filter(entry -> paymentIds.contains(entry.getKey()))
                .flatMap(entry -> entry.getValue().stream())
                .map(ProviderSettlementEntity::getSettledAt)
                .max(Comparator.naturalOrder())
                .orElse(null);
    }

    private BigDecimal refundedAmount(List<RefundEntity> refunds) {
        return money(refunds.stream()
                .map(RefundEntity::getAmount)
                .reduce(ZERO, BigDecimal::add));
    }

    private BigDecimal money(BigDecimal value) {
        if (value == null) {
            return null;
        }
        return value.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private record RefundProblem(String reason, BigDecimal mismatchAmount) {
    }

    private record SettlementDelay(String reason, OffsetDateTime actualSettlementAt) {
    }
}
