package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Money;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

public final class RebalancePlan {
    private RebalancePlan() {}

    public record Target(String assetClass, BigDecimal targetPercent, BigDecimal driftThreshold) {}
    public record Weight(String assetClass, BigDecimal currentValue, BigDecimal currentPercent,
                         BigDecimal targetPercent, BigDecimal drift, boolean drifted) {}
    public record Suggestion(String assetClass, BigDecimal amount) {}

    public static List<Weight> allocation(Map<String, BigDecimal> values, List<Target> targets) {
        var classes = new TreeSet<>(values.keySet());
        var byClass = new HashMap<String, Target>();
        targets.forEach(target -> byClass.put(target.assetClass(), target));
        classes.addAll(byClass.keySet());
        BigDecimal total = total(values);

        return classes.stream().map(asset -> {
            var value = values.getOrDefault(asset, Money.ZERO);
            var actual = PortfolioMath.percent(value, total);
            var target = byClass.getOrDefault(asset, new Target(asset, Money.ZERO, Money.ZERO));
            var drift = actual.subtract(target.targetPercent());
            return new Weight(asset, value, actual, target.targetPercent(), drift,
                    !targets.isEmpty() && drift.abs().compareTo(target.driftThreshold()) > 0);
        }).toList();
    }

    public static List<Suggestion> suggest(Map<String, BigDecimal> values, List<Target> targets, BigDecimal newMoney) {
        var allocation = allocation(values, targets);
        if (allocation.stream().noneMatch(Weight::drifted)) {
            return List.of();
        }
        var total = newMoney == null ? total(values) : total(values).add(newMoney);
        var suggestions = new ArrayList<Suggestion>();
        var remaining = newMoney;
        for (Weight weight : allocation.stream().sorted(Comparator.comparing(Weight::drift)).toList()) {
            var gap = Money.round(total.multiply(weight.targetPercent().movePointLeft(2))
                    .subtract(weight.currentValue()));
            if (remaining != null) {
                gap = Money.round(gap.max(Money.ZERO).min(remaining));
                remaining = remaining.subtract(gap);
            }
            if (gap.signum() != 0) {
                suggestions.add(new Suggestion(weight.assetClass(), gap));
            }
        }
        return List.copyOf(suggestions);
    }

    private static BigDecimal total(Map<String, BigDecimal> values) {
        return values.values().stream().reduce(Money.ZERO, BigDecimal::add);
    }
}
