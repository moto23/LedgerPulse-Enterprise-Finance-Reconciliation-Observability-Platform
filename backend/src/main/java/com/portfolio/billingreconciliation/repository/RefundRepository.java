package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.RefundEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RefundRepository extends JpaRepository<RefundEntity, Long> {
    @org.springframework.data.jpa.repository.Query(value = "select * from effective_refunds order by id", nativeQuery = true)
    List<RefundEntity> findEffective();

    @org.springframework.data.jpa.repository.Query(value = "select * from effective_refunds where order_id = :orderId or payment_id in (:paymentIds) order by id", nativeQuery = true)
    List<RefundEntity> effectiveForCase(String orderId, List<String> paymentIds);

    List<RefundEntity> findByRefundIdStartingWith(String prefix);

    List<RefundEntity> findByOrderId(String orderId);
}
