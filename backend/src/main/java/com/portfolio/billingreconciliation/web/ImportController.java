package com.portfolio.billingreconciliation.web;

import com.portfolio.billingreconciliation.domain.ImportType;
import com.portfolio.billingreconciliation.service.CsvImportService;
import com.portfolio.billingreconciliation.web.dto.ImportErrorResponse;
import com.portfolio.billingreconciliation.web.dto.ImportJobResponse;
import com.portfolio.billingreconciliation.web.dto.ImportQualitySummaryResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/imports")
@Tag(name = "CSV Imports", description = "Import ledgers, inspect validation errors, and review import quality.")
public class ImportController {
    private final CsvImportService csvImportService;

    public ImportController(CsvImportService csvImportService) {
        this.csvImportService = csvImportService;
    }

    @PostMapping(value = "/{type}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Import a ledger CSV", description = "Validates every row and replaces the target ledger only when the file has zero row-level errors. sourceBatchId can be used as an idempotency key.")
    public ImportJobResponse importCsv(
            @PathVariable String type,
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) String sourceBatchId) {
        return csvImportService.importFile(importType(type), file, sourceBatchId);
    }

    @GetMapping
    @Operation(summary = "List recent import jobs")
    public List<ImportJobResponse> recentJobs() {
        return csvImportService.recentJobs();
    }

    @GetMapping("/{jobId}/errors")
    @Operation(summary = "List row-level import errors")
    public List<ImportErrorResponse> errors(@PathVariable Long jobId) {
        return csvImportService.errors(jobId);
    }

    @GetMapping("/quality")
    @Operation(summary = "Summarize import data quality", description = "Returns aggregate row counts, error counts, error rate, and the top error columns.")
    public ImportQualitySummaryResponse qualitySummary() {
        return csvImportService.qualitySummary();
    }

    private ImportType importType(String value) {
        String normalized = value.replace("-", "_").toUpperCase();
        return switch (normalized) {
            case "ORDERS" -> ImportType.ORDERS;
            case "PAYMENTS" -> ImportType.PAYMENTS;
            case "REFUNDS" -> ImportType.REFUNDS;
            case "PROVIDER_SETTLEMENTS", "SETTLEMENTS" -> ImportType.PROVIDER_SETTLEMENTS;
            default -> throw new IllegalArgumentException("Unsupported import type: " + value);
        };
    }
}
