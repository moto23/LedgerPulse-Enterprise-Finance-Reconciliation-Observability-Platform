package com.portfolio.billingreconciliation.web;

import com.portfolio.billingreconciliation.investigation.EvidencePacket;
import com.portfolio.billingreconciliation.security.InvestigationTools;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class InvestigationEvidenceController {
    private final InvestigationTools tools;

    InvestigationEvidenceController(InvestigationTools tools) { this.tools = tools; }

    @GetMapping("/api/cases/{id}/evidence-packet")
    EvidencePacket.Versioned packet(@PathVariable UUID id) {
        return tools.getCaseEvidence(id);
    }
}
