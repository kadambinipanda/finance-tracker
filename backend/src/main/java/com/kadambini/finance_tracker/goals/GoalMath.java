package com.kadambini.finance_tracker.goals;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

public final class GoalMath {
    private static final MathContext MC = MathContext.DECIMAL128;
    private static final BigDecimal ONE = BigDecimal.ONE;
    private static final BigDecimal THREE = BigDecimal.valueOf(3);

    private GoalMath() {}

    public enum Progress { ON_TRACK, BEHIND }

    public record Plan(int months, BigDecimal inflatedTarget, BigDecimal requiredMonthly,
                       BigDecimal neededNow, Progress progress) {}

    public static Plan plan(LocalDate today, LocalDate due, BigDecimal target, BigDecimal annualReturn,
                            BigDecimal inflation, BigDecimal saved, BigDecimal contributedMonthly) {
        if (!due.isAfter(today)) {
            BigDecimal shortfall = target.subtract(saved).max(BigDecimal.ZERO);
            return new Plan(0, round(target), round(BigDecimal.ZERO), round(shortfall),
                    shortfall.signum() == 0 ? Progress.ON_TRACK : Progress.BEHIND);
        }

        int months = monthsUntil(today, due);
        BigDecimal inflationFactor = monthlyFactor(inflation);
        BigDecimal growthFactor = monthlyFactor(annualReturn);
        BigDecimal futureTarget = target.multiply(inflationFactor.pow(months, MC), MC);
        BigDecimal growth = growthFactor.pow(months, MC);
        BigDecimal shortfall = futureTarget.subtract(saved.multiply(growth, MC)).max(BigDecimal.ZERO);
        BigDecimal monthlyRate = growthFactor.subtract(ONE);
        BigDecimal payment = monthlyRate.signum() == 0
                ? shortfall.divide(BigDecimal.valueOf(months), MC)
                : shortfall.multiply(monthlyRate, MC).divide(growth.subtract(ONE), MC);
        BigDecimal required = round(payment);
        return new Plan(months, round(futureTarget), required, round(BigDecimal.ZERO),
                contributedMonthly.compareTo(required) >= 0 ? Progress.ON_TRACK : Progress.BEHIND);
    }

    static int monthsUntil(LocalDate today, LocalDate due) {
        if (!due.isAfter(today)) {
            return 0;
        }
        int months = Math.toIntExact(ChronoUnit.MONTHS.between(today, due));
        return today.plusMonths(months).isBefore(due) ? months + 1 : months;
    }

    private static BigDecimal monthlyFactor(BigDecimal annualPercent) {
        BigDecimal annualFactor = ONE.add(annualPercent.movePointLeft(2));
        if (annualFactor.signum() <= 0) {
            throw new IllegalArgumentException("Annual percentages must be greater than -100");
        }
        BigDecimal fourthRoot = annualFactor.sqrt(MC).sqrt(MC);
        BigDecimal root = ONE;
        for (int iteration = 0; iteration < 80; iteration++) {
            BigDecimal next = root.add(root)
                    .add(fourthRoot.divide(root.multiply(root, MC), MC)).divide(THREE, MC);
            if (next.subtract(root).abs().compareTo(new BigDecimal("1E-31")) <= 0) {
                return next;
            }
            root = next;
        }
        return root;
    }

    private static BigDecimal round(BigDecimal value) {
        return value.setScale(4, RoundingMode.HALF_UP);
    }
}
