package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.AppLockEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AppLockRepository extends JpaRepository<AppLockEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from AppLockEntity l where l.lockName = :name")
    Optional<AppLockEntity> lockByName(@Param("name") String name);

    @Query(value = "select lock_name from app_locks where lock_name = :name for update skip locked", nativeQuery = true)
    Optional<String> tryLockByName(@Param("name") String name);
}
