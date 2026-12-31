package com.kadambini.finance_tracker.portfolio;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

public final class Xirr {
    private static final MathContext MC = MathContext.DECIMAL128;
    private static final BigDecimal GUESS = new BigDecimal("0.9997389103");
    private static final BigDecimal TOLERANCE = new BigDecimal("1E-20");
    private static final BigDecimal TWO = BigDecimal.valueOf(2);

    private Xirr() {}

    public record CashFlow(LocalDate date, BigDecimal amount) {}

    private record Term(int days, BigDecimal amount) {}

    private record Evaluation(BigDecimal value, BigDecimal derivative) {}

    public static Optional<BigDecimal> calculate(List<CashFlow> flows) {
        Map<LocalDate, BigDecimal> cashByDate = flows.stream().collect(
                Collectors.toMap(CashFlow::date, CashFlow::amount, BigDecimal::add));
        cashByDate.values().removeIf(amount -> amount.signum() == 0);
        Optional<LocalDate> firstDate = cashByDate.keySet().stream().min(Comparator.naturalOrder());
        if (firstDate.isEmpty()) {
            return Optional.empty();
        }
        List<Term> terms = cashByDate.entrySet().stream()
                .map(entry -> new Term(Math.toIntExact(ChronoUnit.DAYS.between(firstDate.get(), entry.getKey())),
                        entry.getValue()))
                .toList();
        if (terms.stream().noneMatch(term -> term.amount().signum() < 0)
                || terms.stream().noneMatch(term -> term.amount().signum() > 0)) {
            return Optional.empty();
        }

        // The daily discount factor turns fractional annual exponents into integer day counts.
        BigDecimal discount = GUESS;
        BigDecimal acceptableResidual = terms.stream().map(term -> term.amount().abs())
                .reduce(BigDecimal.ZERO, BigDecimal::add).multiply(TOLERANCE);
        for (int iteration = 0; iteration < 40; iteration++) {
            Evaluation result = evaluate(terms, discount);
            if (result.value().abs().compareTo(acceptableResidual) <= 0) {
                return Optional.of(annualRate(discount));
            }
            if (result.derivative().signum() == 0) {
                break;
            }
            BigDecimal next = discount.subtract(result.value().divide(result.derivative(), MC), MC);
            if (next.signum() <= 0 || next.compareTo(TWO) > 0 || next.equals(discount)) {
                break;
            }
            discount = next;
        }

        BigDecimal initialValue = evaluate(terms, GUESS).value();
        BigDecimal step = new BigDecimal("0.0001");
        for (int attempt = 0; attempt < 15; attempt++) {
            BigDecimal lower = GUESS.subtract(step).max(new BigDecimal("0.000001"));
            BigDecimal upper = GUESS.add(step);
            BigDecimal lowerValue = evaluate(terms, lower).value();
            BigDecimal upperValue = evaluate(terms, upper).value();
            if (lowerValue.signum() != initialValue.signum()) {
                return Optional.of(annualRate(bisect(terms, lower, GUESS, lowerValue.signum())));
            }
            if (upperValue.signum() != initialValue.signum()) {
                return Optional.of(annualRate(bisect(terms, GUESS, upper, initialValue.signum())));
            }
            step = step.multiply(TWO);
        }
        return Optional.empty();
    }

    private static Evaluation evaluate(List<Term> terms, BigDecimal discount) {
        BigDecimal value = BigDecimal.ZERO;
        BigDecimal derivative = BigDecimal.ZERO;
        for (Term term : terms) {
            BigDecimal discounted = term.amount().multiply(discount.pow(term.days(), MC), MC);
            value = value.add(discounted, MC);
            derivative = derivative.add(discounted.multiply(BigDecimal.valueOf(term.days()), MC), MC);
        }
        return new Evaluation(value, derivative.divide(discount, MC));
    }

    private static BigDecimal bisect(List<Term> terms, BigDecimal lower, BigDecimal upper, int lowerSign) {
        while (upper.subtract(lower).compareTo(TOLERANCE) > 0) {
            BigDecimal midpoint = lower.add(upper).divide(TWO, MC);
            int midpointSign = evaluate(terms, midpoint).value().signum();
            if (midpointSign == 0) {
                return midpoint;
            }
            if (midpointSign == lowerSign) {
                lower = midpoint;
            } else {
                upper = midpoint;
            }
        }
        return lower.add(upper).divide(TWO, MC);
    }

    private static BigDecimal annualRate(BigDecimal discount) {
        return BigDecimal.ONE.divide(discount.pow(365, MC), MC).subtract(BigDecimal.ONE, MC);
    }
}
