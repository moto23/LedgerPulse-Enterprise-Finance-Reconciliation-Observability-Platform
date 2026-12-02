package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.domain.AuditLogEntity;
import com.portfolio.billingreconciliation.domain.OrderEntity;
import com.portfolio.billingreconciliation.repository.AuditLogRepository;
import com.portfolio.billingreconciliation.repository.OrderRepository;
import com.portfolio.billingreconciliation.repository.ReconciliationResultRepository;
import com.portfolio.billingreconciliation.repository.ReconciliationRunRepository;
import com.portfolio.billingreconciliation.service.AuditService;
import com.portfolio.billingreconciliation.service.ReconciliationEngine;
import com.portfolio.billingreconciliation.service.ReconciliationService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ReconciliationLifecycleTest extends ApiAuthFixture {
    private BrowserSession analyst;
    private static final String ENDPOINT = "/api/reconciliation-runs";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private ReconciliationService service;
    @Autowired
    private ReconciliationRunRepository runs;
    @Autowired
    private ReconciliationResultRepository results;
    @Autowired
    private AuditLogRepository audit;
    @Autowired
    private OrderRepository orders;
    @SpyBean
    private ReconciliationEngine engine;
    @SpyBean
    private AuditService auditService;

    @BeforeEach
    void seedLedger() {
        // Run deletion cascades to results and workflow history.
        runs.deleteAllInBatch();
        audit.deleteAllInBatch();
        orders.deleteAllInBatch();
        OrderEntity order = new OrderEntity();
        order.setOrderId("ORDER-1");
        order.setCustomerId("CUSTOMER-1");
        order.setAmount(new BigDecimal("20.00"));
        order.setCurrency("USD");
        order.setOrderCreatedAt(OffsetDateTime.parse("2026-01-01T00:00:00Z"));
        order.setExpectedSettlementDate(LocalDate.parse("2026-01-02"));
        orders.save(order);
    }

    @Test
    void acceptedRunSurvivesUnavailableWorkerAndExecutesOnceWhenPollingResumes() throws Exception {
        long id = start();
        assertThat(runs.findById(id).orElseThrow().getExecutionStartedAt()).isNull();
        assertThat(results.count()).isZero();
        mvc.perform(analyst.request(post(ENDPOINT))).andExpect(status().isConflict());

        service.processPendingRun();
        service.processPendingRun();
        service.executeExistingRun(id);

        mvc.perform(analyst.request(get(ENDPOINT + "/" + id)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.progressPercent").value(100))
                .andExpect(jsonPath("$.resultCount").value(1));
        assertThat(results.count()).isEqualTo(1);
        assertThat(audit.findAll()).filteredOn(event -> event.getAction().equals("RECONCILIATION_COMPLETED"))
                .extracting(AuditLogEntity::getActor).containsExactly("analyst");
        verify(engine, times(1)).reconcile(anyList(), anyList(), anyList(), anyList(), any());
    }

    @Test
    void runtimeErrorAfterResultsAreWrittenRollsBackBeforeRecordingFailure() throws Exception {
        long id = start();
        doThrow(new IllegalStateException("Injected terminal audit failure")).when(auditService)
                .record(eq("RECONCILIATION_COMPLETED"), anyString(), anyString(), anyString());

        service.processPendingRun();
        assertFailed(id, "Injected terminal audit failure");
    }

    @Test
    void laterWorkerTerminatesAbandonedAttemptAfterWorkerDies() throws Exception {
        long id = start();
        crashWorkerAfterResults(id);

        service.processPendingRun();
        service.processPendingRun();

        assertFailed(id, "interrupted");
        verify(engine, times(1)).reconcile(anyList(), anyList(), anyList(), anyList(), any());
    }

    @Test
    void recoveryHonorsCancellationOfAbandonedWork() throws Exception {
        long id = start();
        crashWorkerAfterResults(id);
        requestCancellation(id);

        service.processPendingRun();

        assertThat(service.run(id).status()).isEqualTo("CANCELLED");
        assertThat(results.count()).isZero();
        verify(engine, times(1)).reconcile(anyList(), anyList(), anyList(), anyList(), any());
    }

    @Test
    void queuedCancellationSkipsExecution() throws Exception {
        long id = start();
        requestCancellation(id);
        service.processPendingRun();

        assertThat(service.run(id).status()).isEqualTo("CANCELLED");
        assertThat(runs.findById(id).orElseThrow().getExecutionStartedAt()).isNull();
        verify(engine, times(0)).reconcile(anyList(), anyList(), anyList(), anyList(), any());
    }

    @Test
    void competingWorkerSkipsHealthyExecutionAndCancellationRemainsAvailable() throws Exception {
        long id = start();
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertThat(resume.await(15, TimeUnit.SECONDS)).isTrue();
            return call.callRealMethod();
        }).when(engine).reconcile(anyList(), anyList(), anyList(), anyList(), any());

        try (var pool = Executors.newFixedThreadPool(2)) {
            var active = pool.submit(service::processPendingRun);
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                pool.submit(service::processPendingRun).get(5, TimeUnit.SECONDS);
                assertThat(service.run(id).status()).isEqualTo("STARTED");
                assertThat(service.run(id).progressPercent()).isEqualTo(35);
                requestCancellation(id);
            } finally {
                resume.countDown();
            }
            active.get(10, TimeUnit.SECONDS);
        }

        assertThat(service.run(id).status()).isEqualTo("CANCELLED");
        assertThat(results.count()).isZero();
        verify(engine, times(1)).reconcile(anyList(), anyList(), anyList(), anyList(), any());
    }

    private long start() throws Exception {
        analyst = login(mvc, "analyst");
        String body = mvc.perform(analyst.request(post(ENDPOINT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("STARTED"))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("id").asLong();
    }

    private void requestCancellation(long id) throws Exception {
        mvc.perform(analyst.request(post(ENDPOINT + "/" + id + "/cancel")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cancelRequested").value(true));
    }

    private void crashWorkerAfterResults(long id) {
        doThrow(new AssertionError("Injected worker termination")).when(auditService)
                .record(eq("RECONCILIATION_COMPLETED"), anyString(), anyString(), anyString());
        assertThatThrownBy(service::processPendingRun).isInstanceOf(AssertionError.class);
        assertThat(runs.findById(id).orElseThrow().getExecutionStartedAt()).isNotNull();
        assertThat(service.run(id).status()).isEqualTo("STARTED");
        assertThat(results.count()).isZero();
    }

    private void assertFailed(long id, String reason) {
        var run = service.run(id);
        assertThat(run.status()).isEqualTo("FAILED");
        assertThat(run.finishedAt()).isNotNull();
        assertThat(run.errorMessage()).contains(reason);
        assertThat(run.resultCount()).isZero();
        assertThat(results.count()).isZero();
        assertThat(audit.findAll()).extracting(AuditLogEntity::getAction)
                .containsExactlyInAnyOrder("RECONCILIATION_STARTED", "RECONCILIATION_FAILED");
    }
}
