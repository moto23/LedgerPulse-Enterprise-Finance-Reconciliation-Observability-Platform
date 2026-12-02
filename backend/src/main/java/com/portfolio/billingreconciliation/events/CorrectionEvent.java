package com.portfolio.billingreconciliation.events;

import java.time.Instant;
import java.util.UUID;

public record CorrectionEvent(UUID eventId, String eventType, int schemaVersion, String workspace,
        UUID aggregateId, UUID correlationId, Instant occurredAt, Payload payload) {
    public static final String TYPE = "financial.correction.executed";
    public record Payload(String action) {}

    public String key() { return workspace + ":" + correlationId; }
}
