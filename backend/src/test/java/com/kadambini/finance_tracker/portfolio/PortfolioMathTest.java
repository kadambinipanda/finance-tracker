package com.kadambini.finance_tracker.portfolio;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PortfolioMathTest {
    @Test
    void salesRemoveWeightedAverageCostAndReturnsIncludeCashFlows() {
        var position = PortfolioMath.position(List.of(
                trade(PortfolioMath.Side.BUY, "10", "100"),
                trade(PortfolioMath.Side.SIP, "10", "200"),
                trade(PortfolioMath.Side.SELL, "5", "250"),
                trade(PortfolioMath.Side.DIVIDEND, "1", "50")));

        assertEquals(new BigDecimal("15.000000"), position.units());
        assertEquals(new BigDecimal("2250.0000"), position.costBasis());
        assertEquals(new BigDecimal("150.0000"), position.averageCost());
        assertEquals(new BigDecimal("1300.0000"), position.cashReceived());
    }

    @Test
    void splitsFiscalGainUsingOpeningValueAndOldestSharesFirst() {
        var trades = List.of(trade(PortfolioMath.Side.BUY, "4", "30"),
                trade(PortfolioMath.Side.SELL, "4", "40"), trade(PortfolioMath.Side.DIVIDEND, "1", "5"));
        var gain = PortfolioMath.periodGain(new BigDecimal("3"), new BigDecimal("60.0000"), trades, new BigDecimal("105.0000"));
        assertEquals(new PortfolioMath.PeriodGain(new BigDecimal("70.0000"), new BigDecimal("15.0000"),
                new BigDecimal("5.0000"), new BigDecimal("90.0000")), gain);
        assertEquals(new PortfolioMath.PeriodGain(null, new BigDecimal("15.0000"), new BigDecimal("5.0000"), null),
                PortfolioMath.periodGain(new BigDecimal("3"), null, trades, new BigDecimal("105.0000")));
    }

    @Test
    void rebalancesAtTargetAmountsAndDirectsNewCashWithoutSales() {
        var targets = List.of(new RebalancePlan.Target("EQUITY", new BigDecimal("60"), new BigDecimal("5")),
                new RebalancePlan.Target("DEBT", new BigDecimal("40"), new BigDecimal("5")));
        var values = Map.of("EQUITY", new BigDecimal("800"), "DEBT", new BigDecimal("200"));
        var allocation = RebalancePlan.allocation(values, targets);
        assertTrue(allocation.stream().allMatch(RebalancePlan.Weight::drifted));

        var trades = RebalancePlan.suggest(values, targets, null);
        assertEquals(new BigDecimal("-200.0000"), trades.stream()
                .filter(trade -> trade.assetClass().equals("EQUITY")).findFirst().orElseThrow().amount());
        assertEquals(List.of(new RebalancePlan.Suggestion("DEBT", new BigDecimal("100.0000"))),
                RebalancePlan.suggest(values, targets, new BigDecimal("100")));
    }

    private PortfolioMath.Trade trade(PortfolioMath.Side side, String units, String price) {
        return new PortfolioMath.Trade(side, new BigDecimal(units), new BigDecimal(price), BigDecimal.ZERO,
                LocalDate.of(2026, 1, 1));
    }
}
