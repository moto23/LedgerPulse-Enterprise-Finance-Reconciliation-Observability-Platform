package com.portfolio.billingreconciliation.web;

import com.portfolio.billingreconciliation.service.AuditService;
import com.portfolio.billingreconciliation.web.dto.AuditLogResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/audit-logs")
@Tag(name = "Audit Logs", description = "Operational audit trail for imports and reconciliation runs.")
public class AuditController {
    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    @GetMapping
    @Operation(summary = "List recent audit events")
    public List<AuditLogResponse> recent() {
        return auditService.recent();
    }
}
