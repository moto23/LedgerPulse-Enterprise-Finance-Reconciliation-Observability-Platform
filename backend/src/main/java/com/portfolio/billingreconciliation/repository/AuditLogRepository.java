package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.AuditLogEntity;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface AuditLogRepository extends JpaRepository<AuditLogEntity, Long> {
    List<AuditLogEntity> findTop50ByOrderByCreatedAtDesc();

    @Query("""
            select a from AuditLogEntity a where
              (a.entityType = 'INVESTIGATION_CASE' and a.entityId = :caseId
                  and a.action in ('CASE_UPDATED', 'CASE_NOTE_ADDED'))
              or (a.entityType = 'RECONCILIATION_RESULT' and a.entityId = :resultId and a.action = 'EXCEPTION_UPDATED')
              or (a.entityType = 'RECONCILIATION_RUN' and a.entityId = :runId
                  and a.action in ('RECONCILIATION_STARTED', 'RECONCILIATION_COMPLETED'))
              or (a.entityType = 'SCENARIO_EXECUTION' and a.entityId = :scenarioId and a.action = 'SCENARIO_QUEUED')
            order by a.createdAt asc, a.id asc
            """)
    List<AuditLogEntity> findCaseEvents(String caseId, String resultId, String runId, String scenarioId,
            Pageable page);
}
