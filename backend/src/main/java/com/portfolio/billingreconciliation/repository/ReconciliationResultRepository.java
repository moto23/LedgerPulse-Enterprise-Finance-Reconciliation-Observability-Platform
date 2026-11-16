package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.OperationalStatus;
import com.portfolio.billingreconciliation.domain.ReconciliationResultEntity;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReconciliationResultRepository extends JpaRepository<ReconciliationResultEntity, Long> {
    Page<ReconciliationResultEntity> findByRunId(Long runId, Pageable pageable);

    @Query("""
            select r from ReconciliationResultEntity r
            where r.run.id = :runId
              and r.status <> :matchedStatus
              and (:status is null or r.status = :status)
              and (:operationalStatus is null or r.operationalStatus = :operationalStatus)
              and (:search is null or lower(coalesce(r.orderId, '')) like lower(concat('%', :search, '%'))
                   or lower(coalesce(r.paymentId, '')) like lower(concat('%', :search, '%')))
            order by r.id desc
            """)
    Page<ReconciliationResultEntity> searchExceptions(
            @Param("runId") Long runId,
            @Param("matchedStatus") ReconciliationStatus matchedStatus,
            @Param("status") ReconciliationStatus status,
            @Param("operationalStatus") OperationalStatus operationalStatus,
            @Param("search") String search,
            Pageable pageable);

    List<ReconciliationResultEntity> findByRunIdAndStatusNot(Long runId, ReconciliationStatus status);

    long countByRunIdAndStatus(Long runId, ReconciliationStatus status);

    @Query("select coalesce(sum(abs(r.mismatchAmount)), 0) from ReconciliationResultEntity r where r.run.id = :runId and r.status <> :matchedStatus")
    BigDecimal sumMismatchAmount(@Param("runId") Long runId, @Param("matchedStatus") ReconciliationStatus matchedStatus);

    @Query("select r.status, count(r) from ReconciliationResultEntity r where r.run.id = :runId group by r.status")
    List<Object[]> statusBreakdown(@Param("runId") Long runId);

    @Query("""
            select r from ReconciliationResultEntity r
            where r.run.id = :runId
              and r.status <> :matchedStatus
              and (:status is null or r.status = :status)
              and (:operationalStatus is null or r.operationalStatus = :operationalStatus)
              and (:search is null or lower(coalesce(r.orderId, '')) like lower(concat('%', :search, '%'))
                   or lower(coalesce(r.paymentId, '')) like lower(concat('%', :search, '%')))
            order by r.id asc
            """)
    List<ReconciliationResultEntity> exportExceptions(
            @Param("runId") Long runId,
            @Param("matchedStatus") ReconciliationStatus matchedStatus,
            @Param("status") ReconciliationStatus status,
            @Param("operationalStatus") OperationalStatus operationalStatus,
            @Param("search") String search);
}
