package com.portfolio.billingreconciliation.domain;

import jakarta.persistence.*;
import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.UUID;

@Entity
@Table(name = "scenario_executions")
public class ScenarioExecutionEntity extends AuditedEntity {
    @Id
    private UUID id;
    private String requestKey;
    @Enumerated(EnumType.STRING)
    private ScenarioType scenarioType;
    private long seed;
    private Long runId;
    private String requestedBy;

    protected ScenarioExecutionEntity() {}

    public ScenarioExecutionEntity(UUID id, String requestKey, ScenarioType scenarioType, long seed,
            Long runId, String requestedBy) {
        this.id = id;
        this.requestKey = requestKey;
        this.scenarioType = scenarioType;
        this.seed = seed;
        this.runId = runId;
        this.requestedBy = requestedBy;
    }

    public UUID getId() { return id; }
    public ScenarioType getScenarioType() { return scenarioType; }
    public long getSeed() { return seed; }
    public Long getRunId() { return runId; }
    public String getRequestedBy() { return requestedBy; }

    public static String prefix(UUID id) {
        byte[] bytes = ByteBuffer.allocate(16).putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits()).array();
        return "LAB-" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) + "-";
    }
}
