package com.kadambini.finance_tracker.budgets;

import java.math.BigDecimal;

public enum BudgetStatus {
    ON_TRACK, NEAR_LIMIT, OVER;

    private static final BigDecimal NEAR_THRESHOLD = new BigDecimal("0.80");

    public static BudgetStatus forSpend(BigDecimal spent, BigDecimal limit) {
        if (spent.compareTo(limit) > 0) {
            return OVER;
        }
        return spent.compareTo(limit.multiply(NEAR_THRESHOLD)) >= 0 ? NEAR_LIMIT : ON_TRACK;
    }
}
