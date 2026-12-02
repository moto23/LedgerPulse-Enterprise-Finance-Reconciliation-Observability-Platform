package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.ProviderSettlementEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProviderSettlementRepository extends JpaRepository<ProviderSettlementEntity, Long> {
    @org.springframework.data.jpa.repository.Query(value = "select * from effective_settlements order by id", nativeQuery = true)
    List<ProviderSettlementEntity> findEffective();

    @org.springframework.data.jpa.repository.Query(value = "select * from effective_settlements where payment_id in (:paymentIds) order by id", nativeQuery = true)
    List<ProviderSettlementEntity> effectiveForCase(List<String> paymentIds);

    List<ProviderSettlementEntity> findBySettlementIdStartingWith(String prefix);

    List<ProviderSettlementEntity> findByPaymentId(String paymentId);
}
