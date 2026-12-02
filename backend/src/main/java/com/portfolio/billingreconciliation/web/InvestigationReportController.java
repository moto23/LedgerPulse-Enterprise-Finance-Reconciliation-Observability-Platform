package com.portfolio.billingreconciliation.web;

import com.portfolio.billingreconciliation.artifacts.ReportPublisher;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
class InvestigationReportController {
    private final ReportPublisher publisher;

    InvestigationReportController(ReportPublisher publisher) { this.publisher = publisher; }

    @PostMapping("/api/cases/{caseId}/resolutions/{resolutionId}/report")
    ReportPublisher.Published publish(@PathVariable UUID caseId, @PathVariable UUID resolutionId) {
        return publisher.publish(caseId, resolutionId);
    }
}
