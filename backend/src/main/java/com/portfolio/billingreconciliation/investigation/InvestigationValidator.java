package com.portfolio.billingreconciliation.investigation;

import java.util.*;
import java.util.function.Predicate;

public final class InvestigationValidator {
    private static final int MAX_ITEMS = 12;

    private InvestigationValidator() {}

    public record Validation(boolean accepted, List<String> errors, int verifiedFactCount) {}

    public static Validation validate(EvidencePacket packet, InvestigationResponse response) {
        if (response == null) return new Validation(false, List.of("MISSING_RESPONSE"), 0);
        var observations = new HashMap<String, EvidencePacket.Observation>();
        packet.observations().forEach(row -> observations.put(row.id(), row));
        var evidence = new HashSet<>(observations.keySet());
        packet.timeline().forEach(event -> evidence.add(event.id()));
        packet.recordedActivity().forEach(event -> evidence.add("activity:" + event.eventId()));
        Predicate<List<String>> cites = refs -> refs != null && !refs.isEmpty()
                && all(refs, evidence::contains);
        var errors = new ArrayList<String>();
        if (!text(response.caseSummary()) || !all(response.uncertainties(), InvestigationValidator::text)
                || !all(response.limitations(), InvestigationValidator::text)
                || !all(response.nextInvestigationSteps(), InvestigationValidator::text)) {
            errors.add("INVALID_NARRATIVE");
        }

        Predicate<InvestigationResponse.Finding> finding = item -> text(item.interpretation()) && cites.test(item.citations());
        if ((response.probableRootCause() != null && !finding.test(response.probableRootCause()))
                || !all(response.findings(), finding)) errors.add("INVALID_FINDING_OR_CITATION");

        boolean factsValid = all(response.observedFacts(), fact -> matches(observations.get(fact.citation()), fact));
        if (!factsValid) errors.add("UNSUPPORTED_OBSERVED_FACT");
        var policyCitations = packet.policies().stream()
                .map(com.portfolio.billingreconciliation.artifacts.PolicyRetrieval.Passage::citation)
                .collect(java.util.stream.Collectors.toSet());
        if (!all(response.policyReferences(), reference -> policyCitations.contains(reference)
                && packet.policyReferences().contains(reference))) errors.add("UNKNOWN_POLICY_REFERENCE");
        if (!all(response.recommendedActions(), action -> action.action() != null
                && packet.resolution().availableActions().contains(action.action()) && cites.test(action.citations()))) {
            errors.add("UNSUPPORTED_RECOMMENDATION_OR_CITATION");
        }
        return new Validation(errors.isEmpty(), List.copyOf(errors), factsValid ? response.observedFacts().size() : 0);
    }

    private static boolean matches(EvidencePacket.Observation observation, InvestigationResponse.ObservedFact fact) {
        if (observation == null || fact.field() == null || !text(fact.value())) return false;
        String actual = switch (fact.field()) {
            case TYPE -> observation.type();
            case AMOUNT -> observation.amount();
            case CURRENCY -> observation.currency();
            case STATUS -> observation.status();
        };
        return fact.value().equals(actual);
    }

    private static boolean text(String value) {
        return value != null && !value.isBlank() && value.length() <= 1000;
    }

    private static <T> boolean all(List<T> values, Predicate<T> check) {
        return values != null && values.size() <= MAX_ITEMS && values.stream().allMatch(item -> item != null && check.test(item));
    }
}
