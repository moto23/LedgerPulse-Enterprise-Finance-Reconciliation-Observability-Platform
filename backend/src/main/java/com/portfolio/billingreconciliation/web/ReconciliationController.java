package com.portfolio.billingreconciliation.web;

import com.portfolio.billingreconciliation.service.ReconciliationService;
import com.portfolio.billingreconciliation.web.dto.ReconciliationRunRequest;
import com.portfolio.billingreconciliation.web.dto.ReconciliationRunResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reconciliation-runs")
@Tag(name = "Reconciliation Runs", description = "Run and inspect billing reconciliation executions.")
public class ReconciliationController {
    private final ReconciliationService reconciliationService;

    public ReconciliationController(ReconciliationService reconciliationService) {
        this.reconciliationService = reconciliationService;
    }

    @PostMapping
    @Operation(summary = "Start reconciliation", description = "Creates a run snapshot and starts asynchronous reconciliation execution. Optional body scopes the run by business date, provider, currency, cutoff timezone, and rule config.")
    public ReconciliationRunResponse run(@RequestBody(required = false) ReconciliationRunRequest request) {
        return reconciliationService.startReconciliation(request);
    }

    @GetMapping("/{runId}")
    @Operation(summary = "Get reconciliation run by id", description = "Returns progress, scope, rule config, counters, and final status for a reconciliation run.")
    public ReconciliationRunResponse run(@PathVariable Long runId) {
        return reconciliationService.run(runId);
    }

    @PostMapping("/{runId}/cancel")
    @Operation(summary = "Request reconciliation cancellation", description = "Marks a STARTED reconciliation run for cancellation.")
    public ReconciliationRunResponse cancel(@PathVariable Long runId) {
        return reconciliationService.cancelRun(runId);
    }

    @GetMapping("/latest")
    @Operation(summary = "Get latest reconciliation run")
    public ResponseEntity<ReconciliationRunResponse> latest() {
        var run = reconciliationService.latestRun();
        return run == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(run);
    }
}
