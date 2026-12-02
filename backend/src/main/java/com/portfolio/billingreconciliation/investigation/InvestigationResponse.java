package com.portfolio.billingreconciliation.investigation;

import java.util.List;

/** Provider-independent advisory output. Narrative text is interpretation. */
public record InvestigationResponse(String caseSummary, Finding probableRootCause, List<Finding> findings,
        List<ObservedFact> observedFacts, List<String> policyReferences, List<Recommendation> recommendedActions,
        List<String> uncertainties, List<String> limitations, List<String> nextInvestigationSteps) {
    public record Finding(String interpretation, List<String> citations) {}
    public record ObservedFact(String citation, FactField field, String value) {}
    public enum FactField { TYPE, AMOUNT, CURRENCY, STATUS }
    public record Recommendation(String action, List<String> citations) {}
}
