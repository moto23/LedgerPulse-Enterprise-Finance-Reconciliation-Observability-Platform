package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.OrderEntity;
import java.math.BigDecimal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface OrderRepository extends JpaRepository<OrderEntity, Long> {
    boolean existsByOrderId(String orderId);

    @Query("select coalesce(sum(o.amount), 0) from OrderEntity o")
    BigDecimal sumAmount();
}
