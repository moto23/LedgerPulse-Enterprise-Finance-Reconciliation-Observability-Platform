package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.ProviderSettlementEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProviderSettlementRepository extends JpaRepository<ProviderSettlementEntity, Long> {
    List<ProviderSettlementEntity> findByPaymentId(String paymentId);
}
