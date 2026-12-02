package com.portfolio.billingreconciliation.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.portfolio.billingreconciliation.domain.*;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

public class LedgerEvidence {
    private final Map<String, List<Reference>> byOrder = new HashMap<>();
    private final Map<String, List<Reference>> byPayment = new HashMap<>();

    public LedgerEvidence(List<OrderEntity> orders, List<PaymentEntity> payments, List<RefundEntity> refunds,
            List<ProviderSettlementEntity> settlements) {
        for (var order : orders) {
            add(byOrder, order.getOrderId(), new Reference("ORDER", order.getId(), order.getOrderId(),
                    order.getAmount(), order.getCurrency(), order.getOrderCreatedAt()));
        }
        for (var payment : payments) {
            var reference = new Reference("PAYMENT", payment.getId(), payment.getPaymentId(),
                    payment.getAmount(), payment.getCurrency(), payment.getPaidAt(), payment.getOrderId(), null);
            add(byOrder, payment.getOrderId(), reference);
            add(byPayment, payment.getPaymentId(), reference);
        }
        for (var refund : refunds) {
            var reference = new Reference("REFUND", refund.getId(), refund.getRefundId(),
                    refund.getAmount(), refund.getCurrency(), refund.getRefundedAt(),
                    refund.getOrderId(), refund.getPaymentId());
            add(byOrder, refund.getOrderId(), reference);
            add(byPayment, refund.getPaymentId(), reference);
        }
        for (var settlement : settlements) {
            add(byPayment, settlement.getPaymentId(), new Reference("SETTLEMENT", settlement.getId(),
                    settlement.getSettlementId(), settlement.getAmount(), settlement.getCurrency(),
                    settlement.getSettledAt(), null, settlement.getPaymentId()));
        }
    }

    List<Reference> forResult(ReconciliationResultEntity result) {
        Set<Reference> references = new HashSet<>();
        if (result.getOrderId() != null) {
            references.addAll(byOrder.getOrDefault(result.getOrderId(), List.of()));
        }
        if (result.getPaymentId() != null) {
            // Duplicate results contain multiple payment IDs. Also try the full ID for imported data.
            references.addAll(byPayment.getOrDefault(result.getPaymentId(), List.of()));
            if (result.getStatus() == ReconciliationStatus.DUPLICATE_PAYMENT) {
                references.stream().filter(reference -> reference.kind().equals("PAYMENT"))
                        .map(Reference::identifier).toList()
                        .forEach(id -> references.addAll(byPayment.getOrDefault(id, List.of())));
            }
        }
        return references.stream().sorted(Comparator.comparing(Reference::kind).thenComparing(Reference::recordId))
                .toList();
    }

    private void add(Map<String, List<Reference>> index, String id, Reference reference) {
        if (id != null) {
            index.computeIfAbsent(id, ignored -> new ArrayList<>()).add(reference);
        }
    }

    public record Reference(String kind, Long recordId, String identifier, BigDecimal amount, String currency,
            OffsetDateTime occurredAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) String orderIdentifier,
            @JsonInclude(JsonInclude.Include.NON_NULL) String paymentIdentifier) {
        public Reference(String kind, Long recordId, String identifier, BigDecimal amount, String currency,
                OffsetDateTime occurredAt) {
            this(kind, recordId, identifier, amount, currency, occurredAt, null, null);
        }

        // Preserve the V10 fingerprint when link fields are present in a newer snapshot.
        Reference withoutLinks() {
            return new Reference(kind, recordId, identifier, amount, currency, occurredAt);
        }

        public String evidenceId() {
            return kind + ":" + recordId;
        }
    }
}
