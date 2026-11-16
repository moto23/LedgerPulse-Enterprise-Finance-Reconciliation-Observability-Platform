package com.portfolio.billingreconciliation.service;

import com.portfolio.billingreconciliation.domain.AppLockEntity;
import com.portfolio.billingreconciliation.repository.AppLockRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AppLockService {
    public static final String LEDGER_PROMOTION = "ledger-promotion";
    public static final String RECONCILIATION_EXECUTION = "reconciliation-execution";

    private final AppLockRepository appLockRepository;

    public AppLockService(AppLockRepository appLockRepository) {
        this.appLockRepository = appLockRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void acquire(String lockName, String owner) {
        if (appLockRepository.existsById(lockName)) {
            throw new ConflictException(lockName + " is already running.");
        }
        AppLockEntity lock = new AppLockEntity();
        lock.setLockName(lockName);
        lock.setOwner(owner);
        try {
            appLockRepository.saveAndFlush(lock);
        } catch (DataIntegrityViolationException ex) {
            throw new ConflictException(lockName + " is already running.");
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void release(String lockName) {
        appLockRepository.deleteById(lockName);
    }
}
