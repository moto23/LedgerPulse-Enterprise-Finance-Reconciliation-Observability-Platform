package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.ExceptionWorkflowEventEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ExceptionWorkflowEventRepository extends JpaRepository<ExceptionWorkflowEventEntity, Long> {
    List<ExceptionWorkflowEventEntity> findTop50ByResultIdOrderByCreatedAtDesc(Long resultId);
}
