package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.domain.*;
import com.portfolio.billingreconciliation.repository.*;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Random;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ScenarioService {
    private static final OffsetDateTime PURCHASE = OffsetDateTime.parse("2025-01-01T10:00:00Z");
    private static final String PROVIDER = "ScenarioLab";
    private static final String CURRENCY = "USD";

    private final ScenarioExecutionRepository executions;
    private final ReconciliationService reconciliation;
    private final AppLockRepository locks;
    private final OrderRepository orders;
    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final ProviderSettlementRepository settlements;
    private final AuditService audit;

    public ScenarioService(ScenarioExecutionRepository executions, ReconciliationService reconciliation,
            AppLockRepository locks, OrderRepository orders, PaymentRepository payments,
            RefundRepository refunds, ProviderSettlementRepository settlements, AuditService audit) {
        this.executions = executions;
        this.reconciliation = reconciliation;
        this.locks = locks;
        this.orders = orders;
        this.payments = payments;
        this.refunds = refunds;
        this.settlements = settlements;
        this.audit = audit;
    }

    @Transactional
    public Execution start(ScenarioType type, long seed, String key) {
        if (WorkspaceContext.LEGACY.equals(WorkspaceContext.schema())) {
            throw new AccessDeniedException("Scenario execution requires an isolated synthetic workspace.");
        }
        if (type == null || key == null || key.isBlank() || key.length() > 128) {
            throw new IllegalArgumentException("Specify a scenario type and an Idempotency-Key of 1 to 128 characters.");
        }
        reconciliation.lockAdmission();
        var previous = executions.findByRequestKey(key);
        if (previous.isPresent()) {
            var execution = previous.get();
            if (execution.getScenarioType() != type || execution.getSeed() != seed) {
                throw new ConflictException("The idempotency key was used with a different scenario or seed.");
            }
            return describe(execution);
        }
        UUID id = UUID.randomUUID();
        var run = reconciliation.enqueue(null);
        locks.lockByName(AppLockService.LEDGER_PROMOTION).orElseThrow().advanceLedgerRevision();
        appendRecords(type, seed, ScenarioExecutionEntity.prefix(id));
        var execution = executions.save(new ScenarioExecutionEntity(
                id, key, type, seed, run.id(), OperatorContext.actor()));
        audit.record("SCENARIO_QUEUED", "SCENARIO_EXECUTION", id.toString(), type.name());
        return describe(execution);
    }

    public Execution get(UUID id) {
        return describe(executions.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Unknown scenario execution: " + id)));
    }

    private Execution describe(ScenarioExecutionEntity execution) {
        var run = reconciliation.run(execution.getRunId());
        return new Execution(execution.getId(), execution.getScenarioType(), execution.getSeed(), run.id(),
                run.status(), execution.getScenarioType().expectedStatus(), run.resultCount(), run.errorMessage(),
                execution.getRequestedBy(), execution.getCreatedAt());
    }

    private void appendRecords(ScenarioType type, long seed, String prefix) {
        BigDecimal amount = BigDecimal.valueOf(new Random(seed).nextInt(5000, 50001), 2);
        OrderEntity order = new OrderEntity();
        order.setOrderId(prefix + "O");
        order.setCustomerId(prefix + "C");
        order.setOrderCreatedAt(PURCHASE);
        order.setExpectedSettlementDate(PURCHASE.toLocalDate().plusDays(2));
        order.setCurrency(CURRENCY);
        order.setAmount(amount);
        orders.save(order);

        addCapture(order, prefix, 1, type != ScenarioType.MISSING_SETTLEMENT);
        if (type == ScenarioType.DUPLICATE_PAYMENT) {
            addCapture(order, prefix, 2, true);
        } else if (type == ScenarioType.DUPLICATE_REFUND) {
            for (int index = 1; index <= 2; index++) {
                RefundEntity refund = new RefundEntity();
                refund.setRefundId(prefix + "R" + index);
                refund.setOrderId(order.getOrderId());
                refund.setPaymentId(prefix + "P1");
                refund.setAmount(amount);
                refund.setCurrency(CURRENCY);
                refund.setRefundedAt(PURCHASE.plusDays(index + 2L));
                refunds.save(refund);
            }
        }
    }

    private void addCapture(OrderEntity order, String prefix, int index, boolean settles) {
        PaymentEntity payment = new PaymentEntity();
        payment.setPaymentId(prefix + "P" + index);
        payment.setOrderId(order.getOrderId());
        payment.setProvider(PROVIDER);
        payment.setPaidAt(PURCHASE.plusMinutes(index));
        payment.setCurrency(CURRENCY);
        payment.setAmount(order.getAmount());
        if (settles) {
            payment.setSettlementId(prefix + "S" + index);
        }
        payments.save(payment);
        if (settles) {
            ProviderSettlementEntity settlement = new ProviderSettlementEntity();
            settlement.setSettlementId(payment.getSettlementId());
            settlement.setPaymentId(payment.getPaymentId());
            settlement.setProvider(PROVIDER);
            settlement.setSettledAt(PURCHASE.plusDays(2));
            settlement.setExpectedSettlementDate(order.getExpectedSettlementDate());
            settlement.setCurrency(CURRENCY);
            settlement.setAmount(order.getAmount());
            settlements.save(settlement);
        }
    }

    public record Execution(UUID id, ScenarioType scenario, long seed, long runId, String status,
            ReconciliationStatus expectedStatus, int resultCount, String errorMessage,
            String requestedBy, OffsetDateTime createdAt) {}
}
