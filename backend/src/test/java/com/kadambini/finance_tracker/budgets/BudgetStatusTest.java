package com.kadambini.finance_tracker.budgets;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BudgetStatusTest {
    @Test
    void classifiesExactAndAdjacentThresholds() {
        var limit = new BigDecimal("1000");
        assertEquals(BudgetStatus.ON_TRACK, BudgetStatus.forSpend(new BigDecimal("799.9999"), limit));
        assertEquals(BudgetStatus.NEAR_LIMIT, BudgetStatus.forSpend(new BigDecimal("800"), limit));
        assertEquals(BudgetStatus.NEAR_LIMIT, BudgetStatus.forSpend(new BigDecimal("1000"), limit));
        assertEquals(BudgetStatus.OVER, BudgetStatus.forSpend(new BigDecimal("1000.0001"), limit));
    }
}
