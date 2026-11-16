package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.PaymentEntity;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface PaymentRepository extends JpaRepository<PaymentEntity, Long> {
    List<PaymentEntity> findByOrderId(String orderId);

    @Query("select coalesce(sum(p.amount), 0) from PaymentEntity p")
    BigDecimal sumAmount();
}
