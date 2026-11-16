package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.domain.JobStatus;
import com.portfolio.billingreconciliation.domain.ImportJobEntity;
import com.portfolio.billingreconciliation.domain.ImportType;
import com.portfolio.billingreconciliation.domain.OrderEntity;
import com.portfolio.billingreconciliation.domain.PaymentEntity;
import com.portfolio.billingreconciliation.domain.ProviderSettlementEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationResultEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationRunEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.domain.RefundEntity;
import com.portfolio.billingreconciliation.repository.ImportJobRepository;
import com.portfolio.billingreconciliation.repository.OrderRepository;
import com.portfolio.billingreconciliation.repository.PaymentRepository;
import com.portfolio.billingreconciliation.repository.ProviderSettlementRepository;
import com.portfolio.billingreconciliation.repository.ReconciliationResultRepository;
import com.portfolio.billingreconciliation.repository.ReconciliationRunRepository;
import com.portfolio.billingreconciliation.repository.RefundRepository;
import com.portfolio.billingreconciliation.web.dto.ReconciliationRunRequest;
import com.portfolio.billingreconciliation.web.dto.ReconciliationRunResponse;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
    private final AppLockService appLockService;
    private final MeterRegistry meterRegistry;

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
            AppLockService appLockService,
            MeterRegistry meterRegistry) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
        this.settlementRepository = settlementRepository;
        this.runRepository = runRepository;
        this.resultRepository = resultRepository;
        this.importJobRepository = importJobRepository;
        this.reconciliationEngine = reconciliationEngine;
        this.auditService = auditService;
        this.appLockService = appLockService;
        this.meterRegistry = meterRegistry;
    }

    @Transactional
    public ReconciliationRunResponse runReconciliation() {
        return executeNewRun(new ReconciliationRunRequest(null, null, null, "UTC", 0, java.math.BigDecimal.ZERO.setScale(2)));
    }

    @Transactional
    public ReconciliationRunResponse startReconciliation(ReconciliationRunRequest request) {
        if (runRepository.existsByStatus(JobStatus.STARTED)) {
            throw new ConflictException("A reconciliation run is already active.");
        }
        ReconciliationRunEntity run = prepareRun(request);
        run.setProgressPercent(1);
        run = runRepository.save(run);
        String actor = OperatorContext.actor();
        Long runId = run.getId();
        auditService.record(
                "RECONCILIATION_STARTED",
                "RECONCILIATION_RUN",
                runId.toString(),
                "Reconciliation run queued for asynchronous execution.");
        CompletableFuture.runAsync(() -> {
            OperatorContext.setActor(actor);
            try {
                executeExistingRun(runId);
            } finally {
                OperatorContext.clear();
            }
        });
        return toResponse(run);
    }

    @Transactional
    public ReconciliationRunResponse cancelRun(Long runId) {
        ReconciliationRunEntity run = runRepository.findById(runId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown reconciliation run: " + runId));
        if (run.getStatus() != JobStatus.STARTED) {
            return toResponse(run);
        }
        run.setCancelRequested(true);
        run.setErrorMessage("Cancellation requested by operator.");
        ReconciliationRunEntity saved = runRepository.save(run);
        auditService.record(
                "RECONCILIATION_CANCEL_REQUESTED",
                "RECONCILIATION_RUN",
                runId.toString(),
                "Cancellation requested.");
        return toResponse(saved);
    }

    public ReconciliationRunResponse run(Long runId) {
        return runRepository.findById(runId)
                .map(this::toResponse)
                .orElseThrow(() -> new IllegalArgumentException("Unknown reconciliation run: " + runId));
    }

    @Transactional
    public ReconciliationRunResponse executeNewRun(ReconciliationRunRequest request) {
        ReconciliationRunEntity run = runRepository.save(prepareRun(request));
        return executeRun(run);
    }

    @Transactional
    public ReconciliationRunResponse executeExistingRun(Long runId) {
        ReconciliationRunEntity run = runRepository.findById(runId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown reconciliation run: " + runId));
        return executeRun(run);
    }

    private ReconciliationRunResponse executeRun(ReconciliationRunEntity run) {
        OffsetDateTime startedAt = OffsetDateTime.now();
        appLockService.acquire(AppLockService.RECONCILIATION_EXECUTION, "reconciliation-run-" + run.getId());
        log.info(
                "event=reconciliation_started runId={} totalOrders={} totalPayments={} ruleVersion={} configHash={}",
                run.getId(),
                run.getTotalOrders(),
                run.getTotalPayments(),
                run.getRuleVersion(),
                run.getConfigHash());

        try {
            if (run.isCancelRequested()) {
                return cancel(run, startedAt);
            }
            run.setProgressPercent(15);
            runRepository.saveAndFlush(run);
            ReconciliationRuleConfig ruleConfig = new ReconciliationRuleConfig(
                    run.getSettlementGraceDays(),
                    run.getRefundToleranceAmount());
            List<OrderEntity> orders = scopedOrders(run);
            List<PaymentEntity> payments = scopedPayments(run);
            List<RefundEntity> refunds = scopedRefunds(run);
            List<ProviderSettlementEntity> settlements = scopedSettlements(run);
            run.setTotalOrders(orders.size());
            run.setTotalPayments(payments.size());
            run.setProgressPercent(35);
            runRepository.saveAndFlush(run);
            if (runRepository.findById(run.getId()).orElseThrow().isCancelRequested()) {
                return cancel(run, startedAt);
            }
            List<ReconciliationResultDraft> drafts = reconciliationEngine.reconcile(
                    orders,
                    payments,
                    refunds,
                    settlements,
                    ruleConfig);

            ReconciliationRunEntity savedRun = run;
            List<ReconciliationResultEntity> results = drafts.stream()
                    .map(draft -> toEntity(savedRun, draft))
                    .toList();
            run.setProgressPercent(70);
            runRepository.saveAndFlush(run);
            if (runRepository.findById(run.getId()).orElseThrow().isCancelRequested()) {
                return cancel(run, startedAt);
            }
            resultRepository.saveAll(results);

            int exceptions = (int) drafts.stream()
                    .filter(draft -> draft.status() != ReconciliationStatus.MATCHED)
                    .count();
            int matched = (int) drafts.stream()
                    .filter(draft -> draft.status() == ReconciliationStatus.MATCHED)
                    .count();
            run.setExceptionCount(exceptions);
            run.setMatchedCount(matched);
            run.setResultCount(drafts.size());
            run.setProgressPercent(100);
            finish(run, startedAt, JobStatus.COMPLETED);
            ReconciliationRunEntity completed = runRepository.save(run);

            auditService.record(
                    "RECONCILIATION_COMPLETED",
                    "RECONCILIATION_RUN",
                    completed.getId().toString(),
                    "Reconciliation run completed with " + exceptions + " exceptions.");
            recordRunMetrics(completed);
            log.info(
                    "event=reconciliation_finished runId={} status={} matchedCount={} exceptionCount={} resultCount={} durationMs={}",
                    completed.getId(),
                    completed.getStatus(),
                    completed.getMatchedCount(),
                    completed.getExceptionCount(),
                    completed.getResultCount(),
                    completed.getDurationMs());
            return toResponse(completed);
        } catch (ConflictException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            finish(run, startedAt, JobStatus.FAILED);
            run.setErrorMessage(limitMessage(ex.getMessage()));
            ReconciliationRunEntity failed = runRepository.save(run);
            auditService.record(
                    "RECONCILIATION_FAILED",
                    "RECONCILIATION_RUN",
                    failed.getId().toString(),
                    "Reconciliation run failed: " + limitMessage(ex.getMessage()));
            recordRunMetrics(failed);
            log.warn(
                    "event=reconciliation_failed runId={} durationMs={} message=\"{}\"",
                    failed.getId(),
                    failed.getDurationMs(),
                    limitMessage(ex.getMessage()));
            return toResponse(failed);
        } finally {
            appLockService.release(AppLockService.RECONCILIATION_EXECUTION);
        }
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

    private void finish(ReconciliationRunEntity run, OffsetDateTime startedAt, JobStatus status) {
        OffsetDateTime finishedAt = OffsetDateTime.now();
        run.setFinishedAt(finishedAt);
        run.setDurationMs(Duration.between(startedAt, finishedAt).toMillis());
        run.setStatus(status);
    }

    private void recordRunMetrics(ReconciliationRunEntity run) {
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

    private ReconciliationRunResponse cancel(ReconciliationRunEntity run, OffsetDateTime startedAt) {
        run.setProgressPercent(Math.max(run.getProgressPercent(), 1));
        finish(run, startedAt, JobStatus.CANCELLED);
        run.setErrorMessage("Run was cancelled before completion.");
        ReconciliationRunEntity cancelled = runRepository.save(run);
        auditService.record(
                "RECONCILIATION_CANCELLED",
                "RECONCILIATION_RUN",
                cancelled.getId().toString(),
                "Reconciliation run cancelled.");
        recordRunMetrics(cancelled);
        return toResponse(cancelled);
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
        return paymentRepository.findAll().stream()
                .filter(payment -> run.getProvider() == null || run.getProvider().equals(payment.getProvider()))
                .filter(payment -> run.getScopeCurrency() == null || run.getScopeCurrency().equals(payment.getCurrency()))
                .toList();
    }

    private List<RefundEntity> scopedRefunds(ReconciliationRunEntity run) {
        return refundRepository.findAll().stream()
                .filter(refund -> run.getScopeCurrency() == null || run.getScopeCurrency().equals(refund.getCurrency()))
                .toList();
    }

    private List<ProviderSettlementEntity> scopedSettlements(ReconciliationRunEntity run) {
        return settlementRepository.findAll().stream()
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
