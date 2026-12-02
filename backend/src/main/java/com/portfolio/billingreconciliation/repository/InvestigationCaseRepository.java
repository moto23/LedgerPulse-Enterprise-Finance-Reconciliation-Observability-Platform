package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.InvestigationCaseEntity;
import com.portfolio.billingreconciliation.domain.InvestigationCaseEntity.Severity;
import com.portfolio.billingreconciliation.domain.OperationalStatus;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface InvestigationCaseRepository extends JpaRepository<InvestigationCaseEntity, UUID> {
    @Query("select c.fingerprint from InvestigationCaseEntity c where c.fingerprint in :fingerprints")
    List<String> existingFingerprints(Collection<String> fingerprints);

    boolean existsBySourceId(Long sourceId);
    boolean existsBySourceIdAndScenarioIdIsNotNull(Long sourceId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from InvestigationCaseEntity c where c.id = :id")
    Optional<InvestigationCaseEntity> lockById(UUID id);

    @EntityGraph(attributePaths = {"source", "source.run"})
    @Query("""
            select c from InvestigationCaseEntity c
            where (:status is null or c.source.operationalStatus = :status)
              and (:severity is null or c.severity = :severity)
              and (:type is null or c.source.status = :type)
              and (cast(:assignee as String) is null or c.source.assignee = :assignee)
              and (:filterScenario = false or c.scenarioId = :scenarioId)
            """)
    Page<InvestigationCaseEntity> search(OperationalStatus status, Severity severity, ReconciliationStatus type,
            String assignee, boolean filterScenario, UUID scenarioId, Pageable page);
}
