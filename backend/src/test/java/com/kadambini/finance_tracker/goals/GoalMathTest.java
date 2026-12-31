package com.kadambini.finance_tracker.goals;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GoalMathTest {
    private final LocalDate today = LocalDate.of(2026, 1, 1);

    @Test
    void inflatesTheTargetAndHandlesZeroReturn() {
        var plan = GoalMath.plan(today, today.plusYears(1), new BigDecimal("100000"),
                BigDecimal.ZERO, new BigDecimal("8"), new BigDecimal("24000"), new BigDecimal("7000"));

        assertEquals(new BigDecimal("108000.0000"), plan.inflatedTarget());
        assertEquals(new BigDecimal("7000.0000"), plan.requiredMonthly());
        assertEquals(GoalMath.Progress.ON_TRACK, plan.progress());
    }

    @Test
    void compoundsExistingSavingsAndContributions() {
        var plan = GoalMath.plan(today, today.plusYears(1), new BigDecimal("100000"),
                new BigDecimal("12"), BigDecimal.ZERO, new BigDecimal("20000"), new BigDecimal("6000"));

        assertEquals(new BigDecimal("6136.0861"), plan.requiredMonthly());
        assertEquals(GoalMath.Progress.BEHIND, plan.progress());
    }

    @Test
    void reportsTheImmediateShortfallForAnExpiredGoal() {
        var plan = GoalMath.plan(today, today.minusDays(1), new BigDecimal("1500"),
                BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("500"), new BigDecimal("10000"));

        assertEquals(0, plan.months());
        assertEquals(new BigDecimal("1000.0000"), plan.neededNow());
        assertEquals(GoalMath.Progress.BEHIND, plan.progress());
    }
}
