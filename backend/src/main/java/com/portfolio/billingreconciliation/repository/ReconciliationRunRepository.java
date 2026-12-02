package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.JobStatus;
import com.portfolio.billingreconciliation.domain.ReconciliationRunEntity;
import jakarta.persistence.LockModeType;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ReconciliationRunRepository extends JpaRepository<ReconciliationRunEntity, Long> {
    Optional<ReconciliationRunEntity> findTopByOrderByStartedAtDesc();

    boolean existsByStatus(JobStatus status);

    Optional<ReconciliationRunEntity> findFirstByStatusOrderByIdAsc(JobStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ReconciliationRunEntity r where r.id = :id")
    Optional<ReconciliationRunEntity> lockById(Long id);

    @Modifying
    @Query("""
            update ReconciliationRunEntity r
            set r.executionStartedAt = :startedAt, r.progressPercent = 15, r.updatedAt = :startedAt
            where r.id = :id and r.status = :status and r.cancelRequested = false and r.executionStartedAt is null
            """)
    int markExecutionStarted(Long id, JobStatus status, OffsetDateTime startedAt);

    @Modifying
    @Query("""
            update ReconciliationRunEntity r set r.progressPercent = :progress, r.updatedAt = :now
            where r.id = :id and r.status = :status and r.cancelRequested = false
            """)
    int updateProgress(Long id, JobStatus status, int progress, OffsetDateTime now);
}
