package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.JobStatus;
import com.portfolio.billingreconciliation.domain.ReconciliationRunEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReconciliationRunRepository extends JpaRepository<ReconciliationRunEntity, Long> {
    Optional<ReconciliationRunEntity> findTopByOrderByStartedAtDesc();

    boolean existsByStatus(JobStatus status);
}
