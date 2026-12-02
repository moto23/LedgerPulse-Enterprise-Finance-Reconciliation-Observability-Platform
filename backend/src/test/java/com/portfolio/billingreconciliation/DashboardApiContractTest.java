package com.portfolio.billingreconciliation;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.portfolio.billingreconciliation.domain.ImportErrorEntity;
import com.portfolio.billingreconciliation.domain.ImportJobEntity;
import com.portfolio.billingreconciliation.domain.ImportType;
import com.portfolio.billingreconciliation.domain.JobStatus;
import com.portfolio.billingreconciliation.domain.ReconciliationResultEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationRunEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.repository.ImportErrorRepository;
import com.portfolio.billingreconciliation.repository.ImportJobRepository;
import com.portfolio.billingreconciliation.repository.ExceptionWorkflowEventRepository;
import com.portfolio.billingreconciliation.repository.ReconciliationResultRepository;
import com.portfolio.billingreconciliation.repository.ReconciliationRunRepository;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DashboardApiContractTest extends ApiAuthFixture {
    private BrowserSession manager;
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ReconciliationRunRepository runRepository;

    @Autowired
    private ReconciliationResultRepository resultRepository;

    @Autowired
    private ImportJobRepository importJobRepository;

    @Autowired
    private ImportErrorRepository importErrorRepository;

    @Autowired
    private ExceptionWorkflowEventRepository workflowEventRepository;

    private ReconciliationRunEntity run;
    private ReconciliationResultEntity exceptionResult;

    @BeforeEach
    void authenticate() throws Exception {
        manager = login(mockMvc, "ops-lead");
    }

    private org.springframework.test.web.servlet.ResultActions perform(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(manager.request(request));
    }

    @BeforeEach
    void setUp() {
        importErrorRepository.deleteAllInBatch();
        importJobRepository.deleteAllInBatch();
        workflowEventRepository.deleteAllInBatch();
        resultRepository.deleteAllInBatch();
        runRepository.deleteAllInBatch();

        run = new ReconciliationRunEntity();
        run.setStatus(JobStatus.COMPLETED);
        run.setStartedAt(OffsetDateTime.parse("2026-01-01T10:00:00Z"));
        run.setFinishedAt(OffsetDateTime.parse("2026-01-01T10:00:01Z"));
        run.setTotalOrders(2);
        run.setTotalPayments(2);
        run.setMatchedCount(1);
        run.setExceptionCount(1);
        run.setResultCount(2);
        run.setDurationMs(1000L);
        run = runRepository.save(run);

        resultRepository.save(result(ReconciliationStatus.MATCHED, "ORD-1", "PAY-1", "Aligned", "0.00"));
        exceptionResult = resultRepository.save(result(
                ReconciliationStatus.AMOUNT_MISMATCH,
                "ORD-2",
                "PAY-2",
                "=HYPERLINK(\"https://example.invalid\",\"open\")",
                "-5.00"));

        ImportJobEntity completed = importJob(ImportType.ORDERS, JobStatus.COMPLETED, 2, 0);
        importJobRepository.save(completed);
        ImportJobEntity failed = importJob(ImportType.PAYMENTS, JobStatus.FAILED, 1, 1);
        failed = importJobRepository.save(failed);

        ImportErrorEntity error = new ImportErrorEntity();
        error.setJob(failed);
        error.setRowNumber(2);
        error.setColumnName("amount");
        error.setErrorMessage("Invalid amount");
        error.setRawRecord("PAY-2,ORD-2,not-a-number");
        importErrorRepository.save(error);
    }

    @Test
    void dashboardSummaryMatchesPublishedContract() throws Exception {
        perform(get("/api/dashboard/summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runId").value(run.getId()))
                .andExpect(jsonPath("$.matchedCount").value(1))
                .andExpect(jsonPath("$.exceptionCount").value(1))
                .andExpect(jsonPath("$.statusBreakdown.MATCHED").value(1))
                .andExpect(jsonPath("$.statusBreakdown.AMOUNT_MISMATCH").value(1));
    }

    @Test
    void exceptionsEndpointFiltersByStatusAndSearch() throws Exception {
        perform(get("/api/dashboard/exceptions")
                        .param("status", "AMOUNT_MISMATCH")
                        .param("search", "PAY-2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].status").value("AMOUNT_MISMATCH"))
                .andExpect(jsonPath("$.items[0].operationalStatus").value("OPEN"))
                .andExpect(jsonPath("$.items[0].orderId").value("ORD-2"))
                .andExpect(jsonPath("$.items[0].paymentId").value("PAY-2"));
    }

    @Test
    void exceptionWorkflowCanAssignInvestigateAndResolve() throws Exception {
        perform(patch("/api/dashboard/exceptions/{resultId}", exceptionResult.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "operationalStatus": "INVESTIGATING",
                                  "assignee": "ops-analyst",
                                  "operationsNote": "Provider amount requires review."
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operationalStatus").value("INVESTIGATING"))
                .andExpect(jsonPath("$.assignee").value("ops-analyst"))
                .andExpect(jsonPath("$.operationsNote").value("Provider amount requires review."))
                .andExpect(jsonPath("$.resolvedAt").doesNotExist());

        perform(patch("/api/dashboard/exceptions/{resultId}", exceptionResult.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "operationalStatus": "RESOLVED",
                                  "assignee": "ops-analyst",
                                  "operationsNote": "Provider sent corrected settlement file.",
                                  "resolutionReason": "Corrected by provider adjustment."
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operationalStatus").value("RESOLVED"))
                .andExpect(jsonPath("$.resolutionReason").value("Corrected by provider adjustment."))
                .andExpect(jsonPath("$.resolvedAt").exists());

        perform(get("/api/dashboard/exceptions")
                        .param("operationalStatus", "RESOLVED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].operationalStatus").value("RESOLVED"));

        perform(get("/api/dashboard/exceptions/{resultId}/events", exceptionResult.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].fromStatus").value("INVESTIGATING"))
                .andExpect(jsonPath("$[0].toStatus").value("RESOLVED"))
                .andExpect(jsonPath("$[0].actor").value("ops-lead"))
                .andExpect(jsonPath("$[1].fromStatus").value("OPEN"))
                .andExpect(jsonPath("$[1].toStatus").value("INVESTIGATING"));
    }

    @Test
    void resolvedExceptionRequiresResolutionReason() throws Exception {
        perform(patch("/api/dashboard/exceptions/{resultId}", exceptionResult.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "operationalStatus": "RESOLVED",
                                  "assignee": "ops-analyst"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("resolutionReason is required when resolving or waiving an exception."));
    }

    @Test
    void importQualityEndpointSummarizesFailedRowsAndTopColumns() throws Exception {
        perform(get("/api/imports/quality"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recentJobCount").value(2))
                .andExpect(jsonPath("$.completedJobCount").value(1))
                .andExpect(jsonPath("$.failedJobCount").value(1))
                .andExpect(jsonPath("$.rowsProcessed").value(3))
                .andExpect(jsonPath("$.errorCount").value(1))
                .andExpect(jsonPath("$.topErrorColumns[0].columnName").value("amount"))
                .andExpect(jsonPath("$.topErrorColumns[0].errorCount").value(1));
    }

    @Test
    void exportEscapesSpreadsheetFormulaPayloads() throws Exception {
        MvcResult asyncResult = perform(get("/api/dashboard/exceptions/export"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("reconciliation-exceptions.csv")))
                .andExpect(content().string(containsString("operational_status")))
                .andExpect(content().string(containsString("\"'=HYPERLINK(\"\"https://example.invalid\"\",\"\"open\"\")\"")));
    }

    private ReconciliationResultEntity result(
            ReconciliationStatus status,
            String orderId,
            String paymentId,
            String reason,
            String mismatchAmount) {
        ReconciliationResultEntity result = new ReconciliationResultEntity();
        result.setRun(run);
        result.setStatus(status);
        result.setOrderId(orderId);
        result.setPaymentId(paymentId);
        result.setReason(reason);
        result.setOrderAmount(new BigDecimal("100.00"));
        result.setPaidAmount(new BigDecimal("95.00"));
        result.setRefundedAmount(BigDecimal.ZERO.setScale(2));
        result.setMismatchAmount(new BigDecimal(mismatchAmount));
        result.setCurrency("USD");
        return result;
    }

    private ImportJobEntity importJob(ImportType type, JobStatus status, int rowsProcessed, int errorCount) {
        ImportJobEntity job = new ImportJobEntity();
        job.setImportType(type);
        job.setFilename(type.name().toLowerCase() + ".csv");
        job.setStatus(status);
        job.setRowsProcessed(rowsProcessed);
        job.setErrorCount(errorCount);
        job.setDurationMs(10L);
        job.setFileHash("hash-" + type.name().toLowerCase());
        job.setIdempotencyKey("batch-" + type.name().toLowerCase() + "-" + status.name().toLowerCase());
        job.setMessage(status.name());
        return job;
    }
}
