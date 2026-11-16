package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.ImportJobEntity;
import com.portfolio.billingreconciliation.domain.ImportType;
import com.portfolio.billingreconciliation.domain.JobStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ImportJobRepository extends JpaRepository<ImportJobEntity, Long> {
    List<ImportJobEntity> findTop20ByOrderByCreatedAtDesc();

    Optional<ImportJobEntity> findTopByImportTypeAndIdempotencyKeyAndStatusOrderByCreatedAtDesc(
            ImportType importType,
            String idempotencyKey,
            JobStatus status);

    Optional<ImportJobEntity> findTopByImportTypeAndStatusOrderByCreatedAtDesc(
            ImportType importType,
            JobStatus status);

    boolean existsByImportTypeAndStatus(ImportType importType, JobStatus status);

    long countByStatus(JobStatus status);

    @Query("select coalesce(sum(j.rowsProcessed), 0) from ImportJobEntity j")
    long sumRowsProcessed();

    @Query("select coalesce(sum(j.errorCount), 0) from ImportJobEntity j")
    long sumErrorCount();
}
