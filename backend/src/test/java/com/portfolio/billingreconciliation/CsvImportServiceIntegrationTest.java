package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import com.portfolio.billingreconciliation.domain.ImportType;
import com.portfolio.billingreconciliation.domain.OrderEntity;
import com.portfolio.billingreconciliation.repository.ImportErrorRepository;
import com.portfolio.billingreconciliation.repository.ImportJobRepository;
import com.portfolio.billingreconciliation.repository.OrderRepository;
import com.portfolio.billingreconciliation.service.CsvImportService;
import com.portfolio.billingreconciliation.web.dto.ImportJobResponse;
import java.math.BigDecimal;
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

    @BeforeEach
    void cleanDatabase() {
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
