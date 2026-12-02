package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.domain.JobStatus;
import com.portfolio.billingreconciliation.domain.ScenarioExecutionEntity;
import com.portfolio.billingreconciliation.domain.ScenarioType;
import com.portfolio.billingreconciliation.domain.ImportJobEntity;
import com.portfolio.billingreconciliation.domain.ImportType;
import com.portfolio.billingreconciliation.domain.OrderEntity;
import com.portfolio.billingreconciliation.domain.PaymentEntity;
import com.portfolio.billingreconciliation.domain.ProviderSettlementEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationResultEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationRunEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.domain.RefundEntity;
import com.portfolio.billingreconciliation.repository.AppLockRepository;
import com.portfolio.billingreconciliation.repository.ImportJobRepository;
import com.portfolio.billingreconciliation.repository.OrderRepository;
import com.portfolio.billingreconciliation.repository.PaymentRepository;
import com.portfolio.billingreconciliation.repository.ProviderSettlementRepository;
import com.portfolio.billingreconciliation.repository.ReconciliationResultRepository;
import com.portfolio.billingreconciliation.repository.ReconciliationRunRepository;
import com.portfolio.billingreconciliation.repository.RefundRepository;
import com.portfolio.billingreconciliation.repository.ScenarioExecutionRepository;
import com.portfolio.billingreconciliation.web.dto.ReconciliationRunRequest;
import com.portfolio.billingreconciliation.web.dto.ReconciliationRunResponse;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ReconciliationService {
    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);
    private static final String RULE_VERSION = "2026.06";

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final RefundRepository refundRepository;
    private final ProviderSettlementRepository settlementRepository;
    private final ReconciliationRunRepository runRepository;
    private final ReconciliationResultRepository resultRepository;
    private final ImportJobRepository importJobRepository;
    private final ReconciliationEngine reconciliationEngine;
    private final AuditService auditService;
    private static final String ADMISSION_LOCK = "reconciliation-admission";
    private static final String EXECUTION_LOCK = "reconciliation-execution";

    private final AppLockRepository appLockRepository;
    private final EntityManager entityManager;
    private final TransactionTemplate transaction;
    private final MeterRegistry meterRegistry;
    private final ScenarioExecutionRepository scenarios;
    private final InvestigationCaseService investigationCases;

    public ReconciliationService(
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            RefundRepository refundRepository,
            ProviderSettlementRepository settlementRepository,
            ReconciliationRunRepository runRepository,
            ReconciliationResultRepository resultRepository,
            ImportJobRepository importJobRepository,
            ReconciliationEngine reconciliationEngine,
            AuditService auditService,
            AppLockRepository appLockRepository,
            EntityManager entityManager,
            PlatformTransactionManager transactionManager,
            MeterRegistry meterRegistry,
            ScenarioExecutionRepository scenarios,
            InvestigationCaseService investigationCases) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
        this.settlementRepository = settlementRepository;
        this.runRepository = runRepository;
        this.resultRepository = resultRepository;
        this.importJobRepository = importJobRepository;
        this.reconciliationEngine = reconciliationEngine;
        this.auditService = auditService;
        this.appLockRepository = appLockRepository;
        this.entityManager = entityManager;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.meterRegistry = meterRegistry;
        this.scenarios = scenarios;
        this.investigationCases = investigationCases;
    }

    public ReconciliationRunResponse runReconciliation() {
        return executeNewRun(null);
    }

    public ReconciliationRunResponse startReconciliation(ReconciliationRunRequest request) {
        return transaction.execute(status -> {
            lockAdmission();
            return enqueue(request);
        });
    }

    void lockAdmission() {
        appLockRepository.lockByName(ADMISSION_LOCK).orElseThrow();
    }

    // The caller holds the admission lock and owns the transaction that publishes this run.
    ReconciliationRunResponse enqueue(ReconciliationRunRequest request) {
        if (runRepository.existsByStatus(JobStatus.STARTED)) {
            throw new ConflictException("A reconciliation run is already active.");
        }
        ReconciliationRunEntity run = prepareRun(request);
        run.setRequestedBy(OperatorContext.actor());
        run.setProgressPercent(1);
        runRepository.save(run);
        recordAudit(run, "RECONCILIATION_STARTED", "Reconciliation run queued for asynchronous execution.");
        return toResponse(run);
    }

    public ReconciliationRunResponse cancelRun(Long runId) {
        return transaction.execute(status -> {
            ReconciliationRunEntity run = lockRun(runId);
            if (run.getStatus() == JobStatus.STARTED && !run.isCancelRequested()) {
                run.setCancelRequested(true);
                run.setErrorMessage("Cancellation requested by operator.");
                recordAudit(run, "RECONCILIATION_CANCEL_REQUESTED", "Cancellation requested.");
            }
            return toResponse(run);
        });
    }

    public ReconciliationRunResponse run(Long runId) {
        return runRepository.findById(runId)
                .map(this::toResponse)
                .orElseThrow(() -> new ResourceNotFoundException("Unknown reconciliation run: " + runId));
    }

    public ReconciliationRunResponse executeNewRun(ReconciliationRunRequest request) {
        return executeExistingRun(startReconciliation(request).id());
    }

    public ReconciliationRunResponse executeExistingRun(Long runId) {
        process(runId, true);
        return run(runId);
    }

    public void processPendingRun() {
        runRepository.findFirstByStatusOrderByIdAsc(JobStatus.STARTED)
                .ifPresent(run -> process(run.getId(), false));
    }

    private void process(Long runId, boolean waitForLock) {
        try {
            recordRunMetricsAfterCommit(transaction.execute(status -> {
                if (waitForLock) {
                    appLockRepository.lockByName(EXECUTION_LOCK).orElseThrow();
                } else if (appLockRepository.tryLockByName(EXECUTION_LOCK).isEmpty()) {
                    return null;
                }
                return processLockedRun(runId);
            }));
        } catch (RuntimeException ex) {
            // A failed results transaction has rolled back before this terminal write.
            recordRunMetricsAfterCommit(transaction.execute(status -> {
                if (appLockRepository.tryLockByName(EXECUTION_LOCK).isEmpty()) {
                    return null;
                }
                ReconciliationRunEntity run = lockRun(runId);
                if (run.getStatus() != JobStatus.STARTED || run.getExecutionStartedAt() == null) {
                    return null;
                }
                return asRequester(run, () -> endUnsuccessfulRun(run, limitMessage(ex.getMessage())));
            }));
            log.warn("Reconciliation worker could not complete run {}", runId, ex);
        }
    }

    private ReconciliationRunEntity processLockedRun(Long runId) {
        ReconciliationRunEntity run = runRepository.findById(runId).orElseThrow(() -> new ResourceNotFoundException("Unknown reconciliation run: " + runId));
        if (run.getStatus() != JobStatus.STARTED) {
            return null;
        }
        return asRequester(run, () -> {
            if (run.isCancelRequested() || run.getExecutionStartedAt() != null) {
                return endUnsuccessfulRun(lockRun(runId), "Reconciliation work was interrupted before it committed.");
            }
            // Keep the work transaction free of run-row changes until finalization so cancellation can commit.
            entityManager.detach(run);
            int claimed = transaction.execute(status ->
                    runRepository.markExecutionStarted(runId, JobStatus.STARTED, OffsetDateTime.now()));
            if (claimed == 0) {
                return endUnsuccessfulRun(lockRun(runId), "Reconciliation could not be claimed.");
            }
            return executeRun(run);
        });
    }

    private ReconciliationRunEntity executeRun(ReconciliationRunEntity scope) {
        Long runId = scope.getId();
        ReconciliationRuleConfig ruleConfig = new ReconciliationRuleConfig(
                scope.getSettlementGraceDays(), scope.getRefundToleranceAmount());
        var scenario = scenarios.findByRunId(runId).orElse(null);
        if (scenario != null) {
            appLockRepository.lockByName(AppLockService.LEDGER_PROMOTION).orElseThrow();
        }
        String prefix = scenario == null ? null : ScenarioExecutionEntity.prefix(scenario.getId());
        List<OrderEntity> orders = prefix == null ? scopedOrders(scope) : orderRepository.findByOrderIdStartingWith(prefix);
        List<PaymentEntity> payments = prefix == null ? scopedPayments(scope) : paymentRepository.findByPaymentIdStartingWith(prefix);
        List<RefundEntity> refunds = prefix == null ? scopedRefunds(scope) : refundRepository.findByRefundIdStartingWith(prefix);
        List<ProviderSettlementEntity> settlements = prefix == null ? scopedSettlements(scope)
                : settlementRepository.findBySettlementIdStartingWith(prefix);
        if (scenario != null) {
            ScenarioType type = scenario.getScenarioType();
            if (orders.size() != 1 || payments.size() != (type == ScenarioType.DUPLICATE_PAYMENT ? 2 : 1)
                    || refunds.size() != (type == ScenarioType.DUPLICATE_REFUND ? 2 : 0)
                    || settlements.size() != (type == ScenarioType.MISSING_SETTLEMENT ? 0 : payments.size())) {
                throw new IllegalStateException("Scenario inputs changed before reconciliation.");
            }
        }
        if (!advanceProgress(runId, 35)) {
            return endUnsuccessfulRun(lockRun(runId), "Reconciliation could not advance.");
        }
        List<ReconciliationResultDraft> drafts = reconciliationEngine.reconcile(
                orders, payments, refunds, settlements, ruleConfig);
        advanceProgress(runId, 70);
        ReconciliationRunEntity run = lockRun(runId);
        if (run.isCancelRequested()) {
            return endUnsuccessfulRun(run, null);
        }

        if (scenario != null && (drafts.size() != 1 || drafts.getFirst().status() != scenario.getScenarioType().expectedStatus())) {
            throw new IllegalStateException("Scenario did not produce its expected discrepancy.");
        }
        var savedResults = resultRepository.saveAll(drafts.stream().map(draft -> toEntity(run, draft)).toList());
        var exceptionsToInvestigate = savedResults.stream()
                .filter(result -> result.getStatus() != ReconciliationStatus.MATCHED).toList();
        if (!exceptionsToInvestigate.isEmpty()) {
            investigationCases.materialize(exceptionsToInvestigate, scenario,
                    new LedgerEvidence(orders, payments, refunds, settlements));
        }
        int exceptions = (int) drafts.stream()
                .filter(draft -> draft.status() != ReconciliationStatus.MATCHED)
                .count();
        run.setTotalOrders(orders.size());
        run.setTotalPayments(payments.size());
        run.setExceptionCount(exceptions);
        run.setMatchedCount(drafts.size() - exceptions);
        run.setResultCount(drafts.size());
        run.setProgressPercent(100);
        finish(run, JobStatus.COMPLETED);
        recordAudit(run, "RECONCILIATION_COMPLETED", "Reconciliation run completed with " + exceptions + " exceptions.");
        return run;
    }

    private boolean advanceProgress(Long runId, int progress) {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Reconciliation worker thread was interrupted.");
        }
        return transaction.execute(status ->
                runRepository.updateProgress(runId, JobStatus.STARTED, progress, OffsetDateTime.now())) > 0;
    }

    private ReconciliationRunEntity endUnsuccessfulRun(ReconciliationRunEntity run, String reason) {
        if (run.isCancelRequested()) {
            finish(run, JobStatus.CANCELLED);
            run.setErrorMessage("Run was cancelled before completion.");
            recordAudit(run, "RECONCILIATION_CANCELLED", "Reconciliation run cancelled.");
        } else {
            finish(run, JobStatus.FAILED);
            run.setErrorMessage(reason);
            recordAudit(run, "RECONCILIATION_FAILED", "Reconciliation run failed: " + reason);
        }
        return run;
    }

    private ReconciliationRunEntity lockRun(Long runId) {
        return runRepository.lockById(runId)
                .orElseThrow(() -> new ResourceNotFoundException("Unknown reconciliation run: " + runId));
    }

    private ReconciliationRunEntity asRequester(ReconciliationRunEntity run,
            java.util.function.Supplier<ReconciliationRunEntity> action) {
        String previousActor = OperatorContext.actor();
        OperatorContext.setActor(run.getRequestedBy());
        try {
            return action.get();
        } finally {
            OperatorContext.setActor(previousActor);
        }
    }

    private void recordAudit(ReconciliationRunEntity run, String action, String reason) {
        auditService.record(action, "RECONCILIATION_RUN", run.getId().toString(), reason);
    }

    public ReconciliationRunResponse latestRun() {
        return runRepository.findTopByOrderByStartedAtDesc()
                .map(this::toResponse)
                .orElse(null);
    }

    private ReconciliationRunEntity prepareRun(ReconciliationRunRequest request) {
        ReconciliationRunRequest normalized = request == null
                ? new ReconciliationRunRequest(null, null, null, "UTC", 0, java.math.BigDecimal.ZERO.setScale(2))
                : request;
        ReconciliationRunEntity run = new ReconciliationRunEntity();
        run.setStatus(JobStatus.STARTED);
        run.setStartedAt(OffsetDateTime.now());
        run.setTotalOrders((int) orderRepository.count());
        run.setTotalPayments((int) paymentRepository.count());
        run.setBusinessDate(normalized.businessDate());
        run.setProvider(limit(optional(normalized.provider()), 64));
        run.setScopeCurrency(normalizeCurrency(normalized.currency()));
        run.setCutoffTimezone(normalized.cutoffTimezone() == null || normalized.cutoffTimezone().isBlank()
                ? "UTC"
                : limit(normalized.cutoffTimezone().trim(), 64));
        run.setSettlementGraceDays(Math.max(0, normalized.settlementGraceDays() == null ? 0 : normalized.settlementGraceDays()));
        java.math.BigDecimal tolerance = normalized.refundToleranceAmount() == null
                ? java.math.BigDecimal.ZERO
                : normalized.refundToleranceAmount();
        run.setRefundToleranceAmount(tolerance.setScale(2, java.math.RoundingMode.HALF_UP));
        run.setRuleVersion(RULE_VERSION);
        run.setDatasetSnapshot(datasetSnapshot());
        run.setConfigHash(configHash(run.getRuleVersion(), run.getDatasetSnapshot(), run));
        return run;
    }

    private ReconciliationResultEntity toEntity(ReconciliationRunEntity run, ReconciliationResultDraft draft) {
        ReconciliationResultEntity result = new ReconciliationResultEntity();
        result.setRun(run);
        result.setStatus(draft.status());
        result.setOrderId(draft.orderId());
        result.setPaymentId(draft.paymentId());
        result.setReason(draft.reason());
        result.setOrderAmount(draft.orderAmount());
        result.setPaidAmount(draft.paidAmount());
        result.setRefundedAmount(draft.refundedAmount());
        result.setMismatchAmount(draft.mismatchAmount());
        result.setCurrency(draft.currency());
        result.setExpectedSettlementDate(draft.expectedSettlementDate());
        result.setActualSettlementAt(draft.actualSettlementAt());
        return result;
    }

    private ReconciliationRunResponse toResponse(ReconciliationRunEntity run) {
        return new ReconciliationRunResponse(
                run.getId(),
                run.getStatus().name(),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getBusinessDate(),
                run.getProvider(),
                run.getScopeCurrency(),
                run.getCutoffTimezone(),
                run.getSettlementGraceDays(),
                run.getRefundToleranceAmount(),
                run.getTotalOrders(),
                run.getTotalPayments(),
                run.getMatchedCount(),
                run.getExceptionCount(),
                run.getResultCount(),
                run.getDurationMs(),
                run.getProgressPercent(),
                run.isCancelRequested(),
                run.getErrorMessage(),
                run.getRuleVersion(),
                run.getDatasetSnapshot(),
                run.getConfigHash());
    }

    private void finish(ReconciliationRunEntity run, JobStatus status) {
        OffsetDateTime startedAt = run.getExecutionStartedAt() == null ? run.getStartedAt() : run.getExecutionStartedAt();
        OffsetDateTime finishedAt = OffsetDateTime.now();
        run.setFinishedAt(finishedAt);
        run.setDurationMs(Math.max(0L, Duration.between(startedAt, finishedAt).toMillis()));
        run.setStatus(status);
    }

    private void recordRunMetricsAfterCommit(ReconciliationRunEntity run) {
        if (run == null) {
            return;
        }
        log.info("event=reconciliation_finished runId={} status={} resultCount={} durationMs={}",
                run.getId(), run.getStatus(), run.getResultCount(), run.getDurationMs());
        Timer.builder("billing.reconciliation.duration")
                .description("Reconciliation run duration")
                .tag("status", run.getStatus().name())
                .register(meterRegistry)
                .record(Duration.ofMillis(run.getDurationMs() == null ? 0 : run.getDurationMs()));
        Counter.builder("billing.reconciliation.results")
                .tag("status", run.getStatus().name())
                .register(meterRegistry)
                .increment(run.getResultCount());
        Counter.builder("billing.reconciliation.exceptions")
                .tag("status", run.getStatus().name())
                .register(meterRegistry)
                .increment(run.getExceptionCount());
    }

    private List<OrderEntity> scopedOrders(ReconciliationRunEntity run) {
        ZoneId zone = zone(run.getCutoffTimezone());
        return orderRepository.findAll().stream()
                .filter(order -> run.getBusinessDate() == null
                        || order.getOrderCreatedAt().atZoneSameInstant(zone).toLocalDate().equals(run.getBusinessDate()))
                .filter(order -> run.getScopeCurrency() == null || run.getScopeCurrency().equals(order.getCurrency()))
                .toList();
    }

    private List<PaymentEntity> scopedPayments(ReconciliationRunEntity run) {
        return paymentRepository.findEffective().stream()
                .filter(payment -> run.getProvider() == null || run.getProvider().equals(payment.getProvider()))
                .filter(payment -> run.getScopeCurrency() == null || run.getScopeCurrency().equals(payment.getCurrency()))
                .toList();
    }

    private List<RefundEntity> scopedRefunds(ReconciliationRunEntity run) {
        return refundRepository.findEffective().stream()
                .filter(refund -> run.getScopeCurrency() == null || run.getScopeCurrency().equals(refund.getCurrency()))
                .toList();
    }

    private List<ProviderSettlementEntity> scopedSettlements(ReconciliationRunEntity run) {
        return settlementRepository.findEffective().stream()
                .filter(settlement -> run.getProvider() == null || run.getProvider().equals(settlement.getProvider()))
                .filter(settlement -> run.getScopeCurrency() == null || run.getScopeCurrency().equals(settlement.getCurrency()))
                .toList();
    }

    private ZoneId zone(String cutoffTimezone) {
        try {
            return ZoneId.of(cutoffTimezone == null || cutoffTimezone.isBlank() ? "UTC" : cutoffTimezone);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Invalid cutoffTimezone: " + cutoffTimezone);
        }
    }

    private String datasetSnapshot() {
        StringBuilder snapshot = new StringBuilder();
        snapshot.append('{');
        ImportType[] types = ImportType.values();
        for (int index = 0; index < types.length; index++) {
            ImportType type = types[index];
            if (index > 0) {
                snapshot.append(',');
            }
            snapshot.append('"').append(type.name()).append("\":");
            snapshot.append(importJobRepository.findTopByImportTypeAndStatusOrderByCreatedAtDesc(type, JobStatus.COMPLETED)
                    .map(this::jobSnapshot)
                    .orElse("null"));
        }
        snapshot.append('}');
        return snapshot.toString();
    }

    private String jobSnapshot(ImportJobEntity job) {
        return "{\"jobId\":" + job.getId()
                + ",\"fileHash\":\"" + safe(job.getFileHash()) + "\""
                + ",\"sourceBatchId\":\"" + safe(job.getSourceBatchId()) + "\""
                + ",\"rowsProcessed\":" + job.getRowsProcessed()
                + '}';
    }

    private String safe(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private String configHash(String ruleVersion, String datasetSnapshot, ReconciliationRunEntity run) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String input = ruleVersion + "|" + datasetSnapshot
                    + "|" + run.getBusinessDate()
                    + "|" + run.getProvider()
                    + "|" + run.getScopeCurrency()
                    + "|" + run.getCutoffTimezone()
                    + "|" + run.getSettlementGraceDays()
                    + "|" + run.getRefundToleranceAmount();
            byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 digest is not available.", ex);
        }
    }

    private String limitMessage(String message) {
        if (message == null || message.isBlank()) {
            return "Unexpected reconciliation error.";
        }
        return message.length() > 500 ? message.substring(0, 500) : message;
    }

    private String optional(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private String limit(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }

    private String normalizeCurrency(String currency) {
        if (currency == null || currency.isBlank()) {
            return null;
        }
        String normalized = currency.trim().toUpperCase();
        if (normalized.length() != 3) {
            throw new IllegalArgumentException("currency must be a 3-letter ISO code.");
        }
        return normalized;
    }
}
