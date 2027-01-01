package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Money;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

public final class PortfolioMath {
    public enum Side { BUY, SELL, SIP, DIVIDEND, INTRADAY }

    private static final MathContext MC = MathContext.DECIMAL128;

    private PortfolioMath() {}

    public record Trade(Side type, BigDecimal units, BigDecimal price, BigDecimal fees, LocalDate date) {}

    public record Position(BigDecimal units, BigDecimal costBasis, BigDecimal averageCost,
                           BigDecimal totalBought, BigDecimal cashReceived, List<Xirr.CashFlow> flows) {}

    record PeriodGain(BigDecimal realized, BigDecimal unrealized, BigDecimal dividends, BigDecimal total) {}
    private record Lot(BigDecimal units, BigDecimal cost) {}

    public static Position position(List<Trade> trades) {
        return position(trades, false);
    }

    static Position position(List<Trade> trades, boolean fifo) {
        BigDecimal units = BigDecimal.ZERO.setScale(6);
        BigDecimal basis = Money.ZERO;
        BigDecimal bought = Money.ZERO;
        BigDecimal received = Money.ZERO;
        var flows = new ArrayList<Xirr.CashFlow>();
        var lots = new ArrayDeque<Lot>();
        for (Trade trade : trades) {
            var gross = trade.units().multiply(trade.price());
            BigDecimal cashflow;
            switch (trade.type()) {
                case BUY, SIP -> {
                    var cost = Money.round(gross.add(trade.fees()));
                    units = units.add(trade.units());
                    basis = basis.add(cost);
                    if (fifo) lots.addLast(new Lot(trade.units(), cost));
                    bought = bought.add(cost);
                    cashflow = cost.negate();
                }
                case SELL -> {
                    if (units.compareTo(trade.units()) < 0) {
                        throw new IllegalArgumentException("A sale exceeds the units held on " + trade.date() + ".");
                    }
                    var remaining = units.subtract(trade.units());
                    basis = fifo ? basis.subtract(removeLots(lots, trade.units()))
                            : basis.multiply(remaining, MC).divide(units, MC);
                    units = remaining;
                    cashflow = Money.round(gross.subtract(trade.fees()));
                    received = received.add(cashflow);
                }
                case DIVIDEND, INTRADAY -> {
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

    static PeriodGain periodGain(BigDecimal openingUnits, BigDecimal openingValue, List<Trade> trades,
                                 BigDecimal closingValue) {
        var lots = new ArrayDeque<Lot>();
        // Earlier gains belong to the preceding period. Rebase those shares to the opening market value.
        if (openingUnits.signum() > 0) lots.add(new Lot(openingUnits, openingValue));
        var realized = Money.ZERO;
        var dividends = Money.ZERO;
        for (var trade : trades) {
            var gross = trade.units().multiply(trade.price());
            switch (trade.type()) {
                case BUY, SIP -> lots.addLast(new Lot(trade.units(), Money.round(gross.add(trade.fees()))));
                case SELL -> {
                    var cost = removeLots(lots, trade.units());
                    realized = realized == null || cost == null ? null : realized.add(Money.round(gross.subtract(trade.fees())).subtract(cost));
                }
                case DIVIDEND -> dividends = dividends.add(Money.round(gross.subtract(trade.fees())));
                case INTRADAY -> {
                    if (realized != null) realized = realized.add(Money.round(gross.subtract(trade.fees())));
                }
            }
        }
        var knownCost = lots.stream().allMatch(lot -> lot.cost() != null);
        var unrealized = closingValue == null || !knownCost ? null
                : closingValue.subtract(lots.stream().map(Lot::cost).reduce(Money.ZERO, BigDecimal::add));
        var total = realized == null || unrealized == null ? null : realized.add(unrealized).add(dividends);
        return new PeriodGain(realized, unrealized, dividends, total);
    }

    private static BigDecimal removeLots(ArrayDeque<Lot> lots, BigDecimal units) {
        BigDecimal cost = Money.ZERO;
        while (units.signum() > 0) {
            var lot = lots.removeFirst();
            var sold = units.min(lot.units());
            var soldCost = lot.cost() == null ? null : lot.cost().multiply(sold).divide(lot.units(), 4, RoundingMode.HALF_UP);
            cost = cost == null || soldCost == null ? null : cost.add(soldCost);
            units = units.subtract(sold);
            if (sold.compareTo(lot.units()) < 0) {
                lots.addFirst(new Lot(lot.units().subtract(sold), soldCost == null ? null : lot.cost().subtract(soldCost)));
            }
        }
        return cost;
    }

    public static BigDecimal percent(BigDecimal value, BigDecimal total) {
        return total.signum() == 0 ? Money.ZERO
                : Money.round(value.movePointRight(2).divide(total, MC));
    }
}
