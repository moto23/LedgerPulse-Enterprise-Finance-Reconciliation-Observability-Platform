package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.domain.ImportJobEntity;
import com.portfolio.billingreconciliation.domain.ImportErrorEntity;
import com.portfolio.billingreconciliation.domain.ImportType;
import com.portfolio.billingreconciliation.domain.JobStatus;
import com.portfolio.billingreconciliation.domain.OrderEntity;
import com.portfolio.billingreconciliation.domain.PaymentEntity;
import com.portfolio.billingreconciliation.domain.ProviderSettlementEntity;
import com.portfolio.billingreconciliation.domain.RefundEntity;
import com.portfolio.billingreconciliation.repository.AppLockRepository;
import com.portfolio.billingreconciliation.repository.ImportErrorRepository;
import com.portfolio.billingreconciliation.repository.ImportJobRepository;
import com.portfolio.billingreconciliation.repository.OrderRepository;
import com.portfolio.billingreconciliation.repository.PaymentRepository;
import com.portfolio.billingreconciliation.repository.ProviderSettlementRepository;
import com.portfolio.billingreconciliation.repository.RefundRepository;
import com.portfolio.billingreconciliation.web.dto.ImportErrorColumnResponse;
import com.portfolio.billingreconciliation.web.dto.ImportErrorResponse;
import com.portfolio.billingreconciliation.web.dto.ImportJobResponse;
import com.portfolio.billingreconciliation.web.dto.ImportQualitySummaryResponse;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class CsvImportService {
    private static final Logger log = LoggerFactory.getLogger(CsvImportService.class);
    private static final int BATCH_SIZE = 1000;
    private static final int MAX_RAW_RECORD_LENGTH = 2000;

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final RefundRepository refundRepository;
    private final ProviderSettlementRepository settlementRepository;
    private final ImportJobRepository importJobRepository;
    private final ImportErrorRepository importErrorRepository;
    private final AuditService auditService;
    private final AppLockRepository appLockRepository;
    private final EntityManager entityManager;
    private final TransactionTemplate importTransaction;
    private final MeterRegistry meterRegistry;

    public CsvImportService(
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            RefundRepository refundRepository,
            ProviderSettlementRepository settlementRepository,
            ImportJobRepository importJobRepository,
            ImportErrorRepository importErrorRepository,
            AuditService auditService,
            AppLockRepository appLockRepository,
            EntityManager entityManager,
            PlatformTransactionManager transactionManager,
            MeterRegistry meterRegistry) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
        this.settlementRepository = settlementRepository;
        this.importJobRepository = importJobRepository;
        this.importErrorRepository = importErrorRepository;
        this.auditService = auditService;
        this.appLockRepository = appLockRepository;
        this.entityManager = entityManager;
        this.importTransaction = new TransactionTemplate(transactionManager);
        this.importTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.meterRegistry = meterRegistry;
    }

    public ImportJobResponse importFile(ImportType importType, MultipartFile file) {
        return importFile(importType, file, null);
    }

    public ImportJobResponse importFile(ImportType importType, MultipartFile file, String sourceBatchId) {
        OffsetDateTime startedAt = OffsetDateTime.now();
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("CSV file is required.");
        }
        if (file.getOriginalFilename() == null || !file.getOriginalFilename().toLowerCase().endsWith(".csv")) {
            throw new IllegalArgumentException("Only .csv files are accepted.");
        }
        String fileHash = fileHash(file);
        String normalizedBatchId = normalizeSourceBatchId(sourceBatchId);
        String idempotencyKey = normalizedBatchId != null ? normalizedBatchId : fileHash;
        if (importJobRepository.existsByImportTypeAndStatus(importType, JobStatus.STARTED)) {
            throw new ConflictException(importType + " import is already running.");
        }
        ImportJobResponse duplicate = importJobRepository
                .findTopByImportTypeAndIdempotencyKeyAndStatusOrderByCreatedAtDesc(importType, idempotencyKey, JobStatus.COMPLETED)
                .map(this::toResponse)
                .orElse(null);
        if (duplicate != null) {
            auditService.record(
                    "IMPORT_SKIPPED_DUPLICATE",
                    "IMPORT_JOB",
                    duplicate.id().toString(),
                    importType + " import skipped by idempotency key.");
            Counter.builder("billing.import.duplicate")
                    .tag("type", importType.name())
                    .register(meterRegistry)
                    .increment();
            return duplicate;
        }

        ImportJobEntity job = new ImportJobEntity();
        job.setImportType(importType);
        job.setFilename(file.getOriginalFilename());
        job.setStatus(JobStatus.STARTED);
        job.setRowsProcessed(0);
        job.setErrorCount(0);
        job.setFileHash(fileHash);
        job.setSourceBatchId(normalizedBatchId);
        job.setIdempotencyKey(idempotencyKey);
        job.setMessage("Import started.");
        importTransaction.executeWithoutResult(status -> importJobRepository.save(job));
        log.info(
                "event=import_started jobId={} type={} filename={} sourceBatchId={} fileHash={}",
                job.getId(),
                importType,
                file.getOriginalFilename(),
                normalizedBatchId,
                fileHash);

        ImportJobEntity finished;
        try {
            finished = importTransaction.execute(status -> {
                try {
                    return processImport(importType, file, job, startedAt);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            });
        } catch (RuntimeException ex) {
            job.setStatus(JobStatus.FAILED);
            job.setRowsProcessed(0);
            job.setErrorCount(Math.max(job.getErrorCount(), 1));
            job.setDurationMs(Duration.between(startedAt, OffsetDateTime.now()).toMillis());
            job.setMessage(limitMessage(ex.getMessage()));
            importTransaction.executeWithoutResult(status -> {
                importJobRepository.save(job);
                auditService.record("IMPORT_FAILED", "IMPORT_JOB", job.getId().toString(),
                        importType + " import failed for " + file.getOriginalFilename());
            });
            recordImportMetrics(importType, job);
            log.warn("event=import_failed jobId={} type={} durationMs={}", job.getId(), importType, job.getDurationMs());
            throw new IllegalArgumentException("Import failed: " + limitMessage(ex.getMessage()), ex);
        }
        recordImportMetrics(importType, finished);
        log.info("event=import_finished jobId={} type={} status={} rowsProcessed={} errorCount={} durationMs={}",
                finished.getId(), importType, finished.getStatus(), finished.getRowsProcessed(),
                finished.getErrorCount(), finished.getDurationMs());
        return toResponse(finished);
    }

    private ImportJobEntity processImport(ImportType importType, MultipartFile file,
            ImportJobEntity job, OffsetDateTime startedAt) throws IOException {
        ImportOutcome outcome = switch (importType) {
            case ORDERS -> importOrders(job, file);
            case PAYMENTS -> importPayments(job, file);
            case REFUNDS -> importRefunds(job, file);
            case PROVIDER_SETTLEMENTS -> importSettlements(job, file);
        };
        job.setRowsProcessed(outcome.rowsProcessed());
        job.setErrorCount(outcome.errorCount());
        job.setDurationMs(Duration.between(startedAt, OffsetDateTime.now()).toMillis());
        if (outcome.errorCount() > 0) {
            job.setStatus(JobStatus.FAILED);
            job.setMessage("Validation failed for " + outcome.errorCount()
                    + " rows. Ledger table was not replaced.");
        } else {
            job.setStatus(JobStatus.COMPLETED);
            job.setMessage("Imported " + outcome.rowsProcessed() + " rows.");
        }
        ImportJobEntity saved = importJobRepository.save(job);
        String action = outcome.errorCount() > 0 ? "IMPORT_VALIDATION_FAILED" : "IMPORT_COMPLETED";
        auditService.record(action, "IMPORT_JOB", saved.getId().toString(), saved.getMessage());
        return saved;
    }

    public List<ImportJobResponse> recentJobs() {
        return importJobRepository.findTop20ByOrderByCreatedAtDesc().stream()
                .map(this::toResponse)
                .toList();
    }

    public ImportQualitySummaryResponse qualitySummary() {
        long rows = importJobRepository.sumRowsProcessed();
        long errors = importJobRepository.sumErrorCount();
        long denominator = rows + errors;
        double errorRate = denominator == 0 ? 0 : (double) errors / denominator;
        List<ImportErrorColumnResponse> topColumns = importErrorRepository.topErrorColumns().stream()
                .map(row -> new ImportErrorColumnResponse(String.valueOf(row[0]), ((Number) row[1]).longValue()))
                .toList();
        return new ImportQualitySummaryResponse(
                importJobRepository.count(),
                importJobRepository.countByStatus(JobStatus.COMPLETED),
                importJobRepository.countByStatus(JobStatus.FAILED),
                rows,
                errors,
                errorRate,
                topColumns);
    }

    public List<ImportErrorResponse> errors(Long jobId) {
        if (!importJobRepository.existsById(jobId)) {
            throw new ResourceNotFoundException("Unknown import job: " + jobId);
        }
        return importErrorRepository.findTop100ByJobIdOrderByRowNumberAsc(jobId).stream()
                .map(error -> new ImportErrorResponse(
                        error.getId(),
                        error.getJob().getId(),
                        error.getRowNumber(),
                        error.getColumnName(),
                        error.getErrorMessage(),
                        error.getRawRecord(),
                        error.getCreatedAt()))
                .toList();
    }

    private ImportOutcome importOrders(ImportJobEntity job, MultipartFile file) throws IOException {
        return importRows(job, file, orderRepository, record -> {
            OrderEntity order = new OrderEntity();
            order.setOrderId(required(record, "order_id"));
            order.setCustomerId(required(record, "customer_id"));
            order.setOrderCreatedAt(offsetDateTime(record, "order_created_at"));
            order.setAmount(money(record, "amount"));
            order.setCurrency(required(record, "currency"));
            order.setExpectedSettlementDate(localDate(record, "expected_settlement_date"));
            return order;
        });
    }

    private ImportOutcome importPayments(ImportJobEntity job, MultipartFile file) throws IOException {
        return importRows(job, file, paymentRepository, record -> {
            PaymentEntity payment = new PaymentEntity();
            payment.setPaymentId(required(record, "payment_id"));
            payment.setOrderId(optional(record, "order_id"));
            payment.setProvider(required(record, "provider"));
            payment.setPaidAt(offsetDateTime(record, "paid_at"));
            payment.setAmount(money(record, "amount"));
            payment.setCurrency(required(record, "currency"));
            payment.setSettlementId(optional(record, "settlement_id"));
            return payment;
        });
    }

    private ImportOutcome importRefunds(ImportJobEntity job, MultipartFile file) throws IOException {
        return importRows(job, file, refundRepository, record -> {
            RefundEntity refund = new RefundEntity();
            refund.setRefundId(required(record, "refund_id"));
            refund.setOrderId(optional(record, "order_id"));
            refund.setPaymentId(optional(record, "payment_id"));
            refund.setRefundedAt(offsetDateTime(record, "refunded_at"));
            refund.setAmount(money(record, "amount"));
            refund.setCurrency(required(record, "currency"));
            return refund;
        });
    }

    private ImportOutcome importSettlements(ImportJobEntity job, MultipartFile file) throws IOException {
        return importRows(job, file, settlementRepository, record -> {
            ProviderSettlementEntity settlement = new ProviderSettlementEntity();
            settlement.setSettlementId(required(record, "settlement_id"));
            settlement.setPaymentId(required(record, "payment_id"));
            settlement.setProvider(required(record, "provider"));
            settlement.setSettledAt(offsetDateTime(record, "settled_at"));
            settlement.setAmount(money(record, "amount"));
            settlement.setCurrency(required(record, "currency"));
            settlement.setExpectedSettlementDate(localDate(record, "expected_settlement_date"));
            return settlement;
        });
    }

    private <T> ImportOutcome importRows(
            ImportJobEntity job,
            MultipartFile file,
            JpaRepository<T, Long> repository,
            CsvRowMapper<T> mapper) throws IOException {
        int rowsProcessed = 0;
        int errorCount = 0;
        List<ImportErrorEntity> errors = new java.util.ArrayList<>();
        try (CSVParser parser = parser(file)) {
            for (CSVRecord record : parser) {
                try {
                    mapper.map(record);
                    rowsProcessed++;
                } catch (RuntimeException ex) {
                    errorCount++;
                    errors.add(error(job, record, ex));
                    if (errors.size() >= BATCH_SIZE) {
                        saveInBatches(errors, importErrorRepository);
                        errors.clear();
                    }
                }
            }
        }

        if (!errors.isEmpty()) {
            saveInBatches(errors, importErrorRepository);
        }
        if (errorCount > 0) {
            return new ImportOutcome(rowsProcessed, errorCount);
        }

        // PostgreSQL holds this row lock through the ledger, job and audit commit.
        appLockRepository.lockByName(AppLockService.LEDGER_PROMOTION).orElseThrow().advanceLedgerRevision();
        repository.deleteAllInBatch();
        int persisted = 0;
        List<T> batch = new java.util.ArrayList<>(BATCH_SIZE);
        try (CSVParser parser = parser(file)) {
            for (CSVRecord record : parser) {
                batch.add(mapper.map(record));
                if (batch.size() >= BATCH_SIZE) {
                    persisted += batch.size();
                    repository.saveAll(batch);
                    repository.flush();
                    entityManager.clear();
                    batch.clear();
                }
            }
        }
        if (!batch.isEmpty()) {
            persisted += batch.size();
            repository.saveAll(batch);
            repository.flush();
        }
        return new ImportOutcome(persisted, 0);
    }

    private <T> void saveInBatches(List<T> rows, JpaRepository<T, Long> repository) {
        for (int start = 0; start < rows.size(); start += BATCH_SIZE) {
            int end = Math.min(start + BATCH_SIZE, rows.size());
            repository.saveAll(rows.subList(start, end));
            repository.flush();
            entityManager.clear();
        }
    }

    private CSVParser parser(MultipartFile file) throws IOException {
        CSVFormat format = CSVFormat.DEFAULT.builder()
                .setHeader()
                .setSkipHeaderRecord(true)
                .setTrim(true)
                .build();
        return new CSVParser(new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8), format);
    }

    private String required(CSVRecord record, String column) {
        String value = optional(record, column);
        if (value == null) {
            throw new IllegalArgumentException("Missing required column value: " + column + " at row " + record.getRecordNumber());
        }
        return value;
    }

    private String optional(CSVRecord record, String column) {
        if (!record.isMapped(column)) {
            throw new IllegalArgumentException("Missing required CSV header: " + column);
        }
        String value = record.get(column);
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private OffsetDateTime offsetDateTime(CSVRecord record, String column) {
        return OffsetDateTime.parse(required(record, column));
    }

    private LocalDate localDate(CSVRecord record, String column) {
        return LocalDate.parse(required(record, column));
    }

    private BigDecimal money(CSVRecord record, String column) {
        return new BigDecimal(required(record, column)).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private ImportErrorEntity error(ImportJobEntity job, CSVRecord record, RuntimeException ex) {
        ImportErrorEntity error = new ImportErrorEntity();
        error.setJob(job);
        error.setRowNumber(record.getRecordNumber());
        error.setColumnName(extractColumn(ex.getMessage()));
        error.setErrorMessage(limitMessage(ex.getMessage()));
        error.setRawRecord(limitRawRecord(record));
        return error;
    }

    private String extractColumn(String message) {
        if (message == null) {
            return null;
        }
        String marker = "column value: ";
        int index = message.indexOf(marker);
        if (index < 0) {
            return null;
        }
        String candidate = message.substring(index + marker.length());
        int rowIndex = candidate.indexOf(" at row ");
        return rowIndex >= 0 ? candidate.substring(0, rowIndex) : candidate;
    }

    private String limitRawRecord(CSVRecord record) {
        List<String> values = new java.util.ArrayList<>();
        for (String value : record) {
            values.add(value);
        }
        String raw = String.join(",", values);
        return raw.length() > MAX_RAW_RECORD_LENGTH ? raw.substring(0, MAX_RAW_RECORD_LENGTH) : raw;
    }

    private String limitMessage(String message) {
        if (message == null || message.isBlank()) {
            return "Unexpected import error.";
        }
        return message.length() > 900 ? message.substring(0, 900) : message;
    }

    private ImportJobResponse toResponse(ImportJobEntity job) {
        return new ImportJobResponse(
                job.getId(),
                job.getImportType().name(),
                job.getFilename(),
                job.getStatus().name(),
                job.getRowsProcessed(),
                job.getErrorCount(),
                job.getDurationMs(),
                job.getFileHash(),
                job.getSourceBatchId(),
                job.getIdempotencyKey(),
                job.getMessage(),
                job.getCreatedAt());
    }

    private String normalizeSourceBatchId(String sourceBatchId) {
        if (sourceBatchId == null || sourceBatchId.isBlank()) {
            return null;
        }
        String normalized = sourceBatchId.trim();
        if (normalized.length() > 128) {
            throw new IllegalArgumentException("sourceBatchId must be 128 characters or fewer.");
        }
        return normalized;
    }

    private String fileHash(MultipartFile file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(file.getBytes()));
        } catch (IOException ex) {
            throw new IllegalArgumentException("Could not read uploaded file for hashing.", ex);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 digest is not available.", ex);
        }
    }

    private void recordImportMetrics(ImportType importType, ImportJobEntity job) {
        Timer.builder("billing.import.duration")
                .description("CSV import duration")
                .tag("type", importType.name())
                .tag("status", job.getStatus().name())
                .register(meterRegistry)
                .record(Duration.ofMillis(job.getDurationMs() == null ? 0 : job.getDurationMs()));
        Counter.builder("billing.import.rows")
                .tag("type", importType.name())
                .tag("status", job.getStatus().name())
                .register(meterRegistry)
                .increment(job.getRowsProcessed());
        Counter.builder("billing.import.errors")
                .tag("type", importType.name())
                .tag("status", job.getStatus().name())
                .register(meterRegistry)
                .increment(job.getErrorCount());
    }

    private record ImportOutcome(int rowsProcessed, int errorCount) {
    }

    @FunctionalInterface
    private interface CsvRowMapper<T> {
        T map(CSVRecord record);
    }
}
