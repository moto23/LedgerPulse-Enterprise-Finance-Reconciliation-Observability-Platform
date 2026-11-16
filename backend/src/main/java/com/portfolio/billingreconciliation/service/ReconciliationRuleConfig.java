package com.portfolio.billingreconciliation.service;

import java.math.BigDecimal;

public record ReconciliationRuleConfig(
        int settlementGraceDays,
        BigDecimal refundToleranceAmount) {
    public static ReconciliationRuleConfig defaults() {
        return new ReconciliationRuleConfig(0, BigDecimal.ZERO.setScale(2));
    }
}
