package com.portfolio.billingreconciliation.web;

import com.portfolio.billingreconciliation.domain.OperationalStatus;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.service.DashboardService;
import com.portfolio.billingreconciliation.web.dto.DashboardSummaryResponse;
import com.portfolio.billingreconciliation.web.dto.ExceptionPageResponse;
import com.portfolio.billingreconciliation.web.dto.ExceptionResponse;
import com.portfolio.billingreconciliation.web.dto.ExceptionWorkflowEventResponse;
import com.portfolio.billingreconciliation.web.dto.UpdateExceptionRequest;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/dashboard")
@Tag(name = "Dashboard", description = "Summary, exception queue, and CSV export APIs.")
public class DashboardController {
    private final DashboardService dashboardService;

    public DashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @GetMapping("/summary")
    @Operation(summary = "Get dashboard summary", description = "Returns ledger totals, latest run counters, mismatch amount, and status breakdown.")
    public DashboardSummaryResponse summary(@RequestParam(required = false) Long runId) {
        return dashboardService.summary(runId);
    }

    @GetMapping("/exceptions")
    @Operation(summary = "Search reconciliation exceptions", description = "Returns paginated non-matched results with status and order/payment search filters.")
    public ExceptionPageResponse exceptions(
            @RequestParam(required = false) Long runId,
            @RequestParam(required = false) ReconciliationStatus status,
            @RequestParam(required = false) OperationalStatus operationalStatus,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return dashboardService.exceptions(runId, status, operationalStatus, search, page, size);
    }

    @GetMapping("/exceptions/export")
    @Operation(summary = "Export reconciliation exceptions as CSV", description = "Applies the same filters as the exception queue and escapes spreadsheet formulas.")
    public ResponseEntity<StreamingResponseBody> exportExceptions(
            @RequestParam(required = false) Long runId,
            @RequestParam(required = false) ReconciliationStatus status,
            @RequestParam(required = false) OperationalStatus operationalStatus,
            @RequestParam(required = false) String search) {
        dashboardService.requireRunIfSpecified(runId);
        String schema = WorkspaceContext.schema();
        StreamingResponseBody stream = outputStream -> {
            try (var ignored = WorkspaceContext.open(schema)) {
                dashboardService.streamExceptions(runId, status, operationalStatus, search, outputStream);
            }
        };
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"reconciliation-exceptions.csv\"")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(stream);
    }

    @PatchMapping("/exceptions/{resultId}")
    @Operation(summary = "Update exception workflow state", description = "Assigns, annotates, resolves, or waives an operational exception while preserving audit history.")
    public ExceptionResponse updateException(
            @PathVariable Long resultId,
            @RequestBody UpdateExceptionRequest request,
            HttpServletRequest caller) {
        return dashboardService.updateException(resultId, request, caller.isUserInRole("MANAGER"));
    }

    @GetMapping("/exceptions/{resultId}/events")
    @Operation(summary = "List exception workflow history", description = "Returns the latest workflow transitions for an operational exception.")
    public List<ExceptionWorkflowEventResponse> workflowEvents(@PathVariable Long resultId) {
        return dashboardService.workflowEvents(resultId);
    }
}
