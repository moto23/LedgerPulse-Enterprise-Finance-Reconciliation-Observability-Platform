package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.portfolio.billingreconciliation.domain.ImportType;
import com.portfolio.billingreconciliation.domain.OrderEntity;
import com.portfolio.billingreconciliation.repository.ImportErrorRepository;
import com.portfolio.billingreconciliation.repository.ImportJobRepository;
import com.portfolio.billingreconciliation.repository.OrderRepository;
import com.portfolio.billingreconciliation.service.CsvImportService;
import com.portfolio.billingreconciliation.web.dto.ImportJobResponse;
import com.portfolio.billingreconciliation.repository.AuditLogRepository;
import com.portfolio.billingreconciliation.service.ConflictException;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CsvImportServiceIntegrationTest {
    @Autowired
    private CsvImportService csvImportService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private ImportErrorRepository importErrorRepository;

    @Autowired
    private ImportJobRepository importJobRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @BeforeEach
    void cleanDatabase() {
        auditLogRepository.deleteAllInBatch();
        importErrorRepository.deleteAllInBatch();
        importJobRepository.deleteAllInBatch();
        orderRepository.deleteAllInBatch();
    }

    @Test
    void recordsRowLevelImportErrorsWithoutReplacingExistingLedger() {
        orderRepository.save(order("ORD-EXISTING"));
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "orders.csv",
                "text/csv",
                """
                order_id,customer_id,order_created_at,amount,currency,expected_settlement_date
                ORD-VALID,CUS-001,2026-01-01T10:00:00Z,100.00,USD,2026-01-03
                ORD-BAD,CUS-002,2026-01-01T10:00:00Z,not-a-number,USD,2026-01-03
                """.stripLeading().getBytes());

        ImportJobResponse response = csvImportService.importFile(ImportType.ORDERS, file);

        assertThat(response.status()).isEqualTo("FAILED");
        assertThat(response.rowsProcessed()).isEqualTo(1);
        assertThat(response.errorCount()).isEqualTo(1);
        assertThat(response.durationMs()).isNotNull();
        assertThat(orderRepository.count()).isEqualTo(1);
        assertThat(orderRepository.existsByOrderId("ORD-EXISTING")).isTrue();
        assertThat(orderRepository.existsByOrderId("ORD-VALID")).isFalse();
        assertThat(csvImportService.errors(response.id()))
                .hasSize(1)
                .first()
                .satisfies(error -> {
                    assertThat(error.rowNumber()).isEqualTo(2);
                    assertThat(error.rawRecord()).contains("ORD-BAD");
                });
    }

    @Test
    void skipsCompletedDuplicateImportBySourceBatchId() {
        orderRepository.save(order("OLD"));
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "orders.csv",
                "text/csv",
                """
                order_id,customer_id,order_created_at,amount,currency,expected_settlement_date
                ORD-IDEMPOTENT,CUS-001,2026-01-01T10:00:00Z,100.00,USD,2026-01-03
                """.stripLeading().getBytes());

        ImportJobResponse first = csvImportService.importFile(ImportType.ORDERS, file, "provider-batch-2026-01-01");
        ImportJobResponse second = csvImportService.importFile(ImportType.ORDERS, file, "provider-batch-2026-01-01");

        assertThat(first.status()).isEqualTo("COMPLETED");
        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.idempotencyKey()).isEqualTo("provider-batch-2026-01-01");
        assertThat(second.fileHash()).hasSize(64);
        assertThat(importJobRepository.count()).isEqualTo(1);
        assertThat(orderRepository.count()).isEqualTo(1);
        assertThat(orderRepository.existsByOrderId("ORD-IDEMPOTENT")).isTrue();
    }

    @Test
    void databaseFailureAfterFirstFlushedBatchRestoresOriginalLedger() {
        orderRepository.save(order("OLD"));
        StringBuilder rows = new StringBuilder(HEADER);
        for (int i = 0; i < 1000; i++) {
            rows.append(row("NEW-" + i));
        }
        rows.append(row("NEW-0"));
        var file = new MockMultipartFile("file", "orders.csv", "text/csv",
                rows.toString().getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> csvImportService.importFile(ImportType.ORDERS, file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasRootCauseInstanceOf(java.sql.SQLException.class);

        assertThat(orderRepository.findAll()).extracting(OrderEntity::getOrderId).containsExactly("OLD");
        var job = importJobRepository.findAll().getFirst();
        assertThat(job.getStatus().name()).isEqualTo("FAILED");
        assertThat(job.getErrorCount()).isPositive();
        assertThat(auditLogRepository.findAll()).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo("IMPORT_FAILED");
            assertThat(event.getEntityId()).isEqualTo(job.getId().toString());
        });
    }

    @Test
    void repeatedRejectedBatchRecordsEachFailureAndCanBeCorrected() {
        orderRepository.save(order("OLD"));
        var invalid = new MockMultipartFile("file", "orders.csv", "text/csv",
                (HEADER + row("BAD").replace("100.00", "invalid")).getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 2; i++) {
            assertThat(csvImportService.importFile(ImportType.ORDERS, invalid, "retry").status()).isEqualTo("FAILED");
        }
        assertThat(auditLogRepository.findAll()).extracting(event -> event.getAction())
                .containsExactly("IMPORT_VALIDATION_FAILED", "IMPORT_VALIDATION_FAILED");
        assertThat(orderRepository.findAll()).extracting(OrderEntity::getOrderId).containsExactly("OLD");
        var corrected = new MockMultipartFile("file", "orders.csv", "text/csv",
                (HEADER + row("CORRECTED")).getBytes(StandardCharsets.UTF_8));
        assertThat(csvImportService.importFile(ImportType.ORDERS, corrected, "retry").status()).isEqualTo("COMPLETED");
        assertThat(orderRepository.findAll()).extracting(OrderEntity::getOrderId).containsExactly("CORRECTED");
    }

    private static final String HEADER =
            "order_id,customer_id,order_created_at,amount,currency,expected_settlement_date\n";

    private static String row(String id) {
        return id + ",CUS-001,2026-01-01T10:00:00Z,100.00,USD,2026-01-03\n";
    }

    @Test
    void competingImportSeesOnlyCommittedLedgerDuringReplacement() throws Exception {
        orderRepository.save(order("OLD"));
        var deleted = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var file = new MockMultipartFile("file", "orders.csv", "text/csv",
                (HEADER + row("NEW")).getBytes(StandardCharsets.UTF_8)) {
            private int passes;

            @Override
            public InputStream getInputStream() throws IOException {
                if (++passes == 2) {
                    deleted.countDown();
                    try {
                        if (!resume.await(20, TimeUnit.SECONDS)) {
                            throw new IOException("Timed out waiting for competing request");
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IOException(ex);
                    }
                }
                return super.getInputStream();
            }
        };
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> csvImportService.importFile(ImportType.ORDERS, file, "first"));
            try {
                assertThat(deleted.await(20, TimeUnit.SECONDS)).isTrue();
                assertThat(orderRepository.findAll()).extracting(OrderEntity::getOrderId).containsExactly("OLD");
                assertThatThrownBy(() -> csvImportService.importFile(ImportType.ORDERS, file, "second"))
                        .isInstanceOf(ConflictException.class);
            } finally {
                resume.countDown();
            }
            assertThat(first.get(20, TimeUnit.SECONDS).status()).isEqualTo("COMPLETED");
        }
        assertThat(orderRepository.findAll()).extracting(OrderEntity::getOrderId).containsExactly("NEW");
    }

    private OrderEntity order(String orderId) {
        OrderEntity order = new OrderEntity();
        order.setOrderId(orderId);
        order.setCustomerId("CUS-" + orderId);
        order.setOrderCreatedAt(OffsetDateTime.parse("2026-01-01T10:00:00Z"));
        order.setAmount(new BigDecimal("10.00"));
        order.setCurrency("USD");
        order.setExpectedSettlementDate(LocalDate.parse("2026-01-03"));
        return order;
    }
}
