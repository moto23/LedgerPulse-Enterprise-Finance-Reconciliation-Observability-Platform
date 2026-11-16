package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.RefundEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RefundRepository extends JpaRepository<RefundEntity, Long> {
    List<RefundEntity> findByOrderId(String orderId);
}
