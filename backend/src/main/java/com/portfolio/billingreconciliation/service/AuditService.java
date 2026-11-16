package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.domain.AuditLogEntity;
import com.portfolio.billingreconciliation.repository.AuditLogRepository;
import com.portfolio.billingreconciliation.web.dto.AuditLogResponse;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class AuditService {
    private final AuditLogRepository auditLogRepository;

    public AuditService(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    public void record(String action, String entityType, String entityId, String message) {
        AuditLogEntity audit = new AuditLogEntity();
        audit.setActor(OperatorContext.actor());
        audit.setAction(action);
        audit.setEntityType(entityType);
        audit.setEntityId(entityId);
        audit.setMessage(message);
        auditLogRepository.save(audit);
    }

    public List<AuditLogResponse> recent() {
        return auditLogRepository.findTop50ByOrderByCreatedAtDesc().stream()
                .map(audit -> new AuditLogResponse(
                        audit.getId(),
                        audit.getActor(),
                        audit.getAction(),
                        audit.getEntityType(),
                        audit.getEntityId(),
                        audit.getMessage(),
                        audit.getCreatedAt()))
                .toList();
    }
}
