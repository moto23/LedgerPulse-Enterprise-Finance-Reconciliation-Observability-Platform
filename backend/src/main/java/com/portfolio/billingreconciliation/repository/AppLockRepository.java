package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.AppLockEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AppLockRepository extends JpaRepository<AppLockEntity, String> {
}
