package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.ScenarioExecutionEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ScenarioExecutionRepository extends JpaRepository<ScenarioExecutionEntity, UUID> {
    Optional<ScenarioExecutionEntity> findByRequestKey(String requestKey);
    Optional<ScenarioExecutionEntity> findByRunId(Long runId);
}
