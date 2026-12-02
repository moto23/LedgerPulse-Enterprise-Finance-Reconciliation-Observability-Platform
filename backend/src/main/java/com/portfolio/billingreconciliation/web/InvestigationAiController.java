package com.portfolio.billingreconciliation.web;

import com.portfolio.billingreconciliation.investigation.InvestigationAiService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
class InvestigationAiController {
    private final InvestigationAiService service;

    InvestigationAiController(InvestigationAiService service) { this.service = service; }

    @PostMapping("/api/cases/{id}/ai-investigation")
    ResponseEntity<InvestigationAiService.Result> investigate(@PathVariable UUID id) {
        var result = service.investigate(id);
        return ResponseEntity.status(result.validation().accepted() ? HttpStatus.OK : HttpStatus.UNPROCESSABLE_ENTITY).body(result);
    }
}
