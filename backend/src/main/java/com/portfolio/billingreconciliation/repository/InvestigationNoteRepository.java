package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.InvestigationNoteEntity;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InvestigationNoteRepository extends JpaRepository<InvestigationNoteEntity, UUID> {
    Page<InvestigationNoteEntity> findByCaseId(UUID caseId, Pageable page);
}
