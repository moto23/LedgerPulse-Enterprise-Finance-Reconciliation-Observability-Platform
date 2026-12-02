package com.portfolio.billingreconciliation.investigation;

import com.portfolio.billingreconciliation.security.InvestigationTools;
import java.util.UUID;
import java.util.function.BiFunction;

enum InvestigationTool {
    CASE_EVIDENCE("getCaseEvidence", "Read the authorized case evidence packet.", InvestigationTools::getCaseEvidence),
    TRANSACTION_HISTORY("getTransactionHistory", "Read the case's historical financial observations.", InvestigationTools::getTransactionHistory),
    EVENT_TIMELINE("getEventTimeline", "Read the sourced timeline for the case.", InvestigationTools::getEventTimeline),
    ACTIONS("getAvailableResolutionActions", "List currently supported corrective actions.", InvestigationTools::getAvailableResolutionActions),
    SIMULATION("simulateResolution", "Read the deterministic simulation and its limitations.", InvestigationTools::simulateResolution),
    POLICY("searchResolutionPolicy", "Read ranked versioned policy passages for the bound case.", InvestigationTools::searchResolutionPolicy);

    static final String NO_ARGUMENTS = """
            {"type":"object","properties":{},"additionalProperties":false}
            """;
    final String name;
    final String description;
    final BiFunction<InvestigationTools, UUID, Object> read;

    InvestigationTool(String name, String description, BiFunction<InvestigationTools, UUID, Object> read) {
        this.name = name;
        this.description = description;
        this.read = read;
    }
}
