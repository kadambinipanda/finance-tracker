package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Money;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public final class PortfolioMath {
    public enum Side { BUY, SELL, SIP, DIVIDEND }

    private static final MathContext MC = MathContext.DECIMAL128;

    private PortfolioMath() {}

    public record Trade(Side type, BigDecimal units, BigDecimal price, BigDecimal fees, LocalDate date) {}

    public record Position(BigDecimal units, BigDecimal costBasis, BigDecimal averageCost,
                           BigDecimal totalBought, BigDecimal cashReceived, List<Xirr.CashFlow> flows) {}

    public static Position position(List<Trade> trades) {
        BigDecimal units = BigDecimal.ZERO.setScale(6);
        BigDecimal basis = Money.ZERO;
        BigDecimal bought = Money.ZERO;
        BigDecimal received = Money.ZERO;
        var flows = new ArrayList<Xirr.CashFlow>();
        for (Trade trade : trades) {
            var gross = trade.units().multiply(trade.price());
            BigDecimal cashflow;
            switch (trade.type()) {
                case BUY, SIP -> {
                    var cost = Money.round(gross.add(trade.fees()));
                    units = units.add(trade.units());
                    basis = basis.add(cost);
                    bought = bought.add(cost);
                    cashflow = cost.negate();
                }
                case SELL -> {
                    if (units.compareTo(trade.units()) < 0) {
                        throw new IllegalArgumentException("A sale exceeds the units held on " + trade.date() + ".");
                    }
                    var remaining = units.subtract(trade.units());
                    basis = basis.multiply(remaining, MC).divide(units, MC);
                    units = remaining;
                    cashflow = Money.round(gross.subtract(trade.fees()));
                    received = received.add(cashflow);
                }
                case DIVIDEND -> {
                    cashflow = Money.round(gross.subtract(trade.fees()));
                    received = received.add(cashflow);
                }
                default -> throw new IllegalStateException();
            }
            flows.add(new Xirr.CashFlow(trade.date(), cashflow));
        }
        BigDecimal average = units.signum() == 0 ? Money.ZERO : Money.round(basis.divide(units, MC));
        return new Position(units, Money.round(basis), average, bought, received, List.copyOf(flows));
    }

    public static BigDecimal percent(BigDecimal value, BigDecimal total) {
        return total.signum() == 0 ? Money.ZERO
                : Money.round(value.movePointRight(2).divide(total, MC));
    }
}
