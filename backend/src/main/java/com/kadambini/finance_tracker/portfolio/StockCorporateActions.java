package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.portfolio.PortfolioMath.Side;
import com.kadambini.finance_tracker.portfolio.PortfolioService.TaxTrade;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Repository
class StockCorporateActions {
    record Action(long legacyInstrumentId, long currentInstrumentId, LocalDate effectiveDate, BigDecimal splitRatio,
                  LocalDate bonusDate, BigDecimal bonusPerShare, String currentIsin) {
        boolean beforeSplit(LocalDate date) {
            return date.isBefore(effectiveDate);
        }
    }

    record Actions(Map<Long, Action> byLegacy, Map<Long, Action> byCurrent) {
        long canonicalId(long instrumentId) {
            var action = byLegacy.get(instrumentId);
            return action == null ? instrumentId : action.currentInstrumentId();
        }

        Set<Long> relatedIds(Collection<Long> ids) {
            var related = new HashSet<>(ids);
            for (long id : ids) {
                var action = byLegacy.get(id);
                if (action != null) related.add(action.currentInstrumentId());
                action = byCurrent.get(id);
                if (action != null) related.add(action.legacyInstrumentId());
            }
            return related;
        }

        // Normalize historical share quantities to the post-split basis while retaining execution cash flows.
        List<TaxTrade> normalize(List<TaxTrade> trades, LocalDate through) {
            if (byLegacy.isEmpty()) return trades;
            var adjusted = new ArrayList<TaxTrade>();
            var eligible = new HashMap<Action, Map<String, BigDecimal>>();
            for (var trade : trades) {
                var action = byLegacy.get(trade.instrumentId());
                if (action == null) {
                    adjusted.add(trade);
                    continue;
                }
                var ratio = trade.type() == Side.DIVIDEND || !action.beforeSplit(trade.date())
                        ? BigDecimal.ONE : action.splitRatio();
                adjusted.add(new TaxTrade(trade.id(), action.currentInstrumentId(), trade.broker(), trade.type(),
                        trade.units().multiply(ratio), trade.price().divide(ratio, MathContext.DECIMAL128),
                        trade.fees(), trade.date(), trade.intradaySaleId()));
                if (action.bonusDate() != null && !action.bonusDate().isAfter(through)
                        && action.beforeSplit(trade.date()) && trade.type() != Side.DIVIDEND) {
                    var signedUnits = trade.type() == Side.SELL ? trade.units().negate() : trade.units();
                    eligible.computeIfAbsent(action, ignored -> new HashMap<>())
                            .merge(trade.broker(), signedUnits, BigDecimal::add);
                }
            }
            eligible.forEach((action, balances) -> balances.forEach((broker, units) -> {
                if (units.signum() > 0) {
                    var bonusUnits = units.multiply(action.splitRatio()).multiply(action.bonusPerShare());
                    adjusted.add(new TaxTrade(0, action.currentInstrumentId(), broker, Side.BUY, bonusUnits,
                            BigDecimal.ZERO, BigDecimal.ZERO, action.bonusDate()));
                }
            }));
            return adjusted.stream().sorted(Comparator.comparing(TaxTrade::date).thenComparingLong(TaxTrade::id)).toList();
        }
    }

    private final JdbcClient db;

    StockCorporateActions(JdbcClient db) {
        this.db = db;
    }

    Actions forUser(long user) {
        var byLegacy = new HashMap<Long, Action>();
        var byCurrent = new HashMap<Long, Action>();
        db.sql("""
                SELECT legacy_instrument_id, current_instrument_id, effective_date, split_ratio, bonus_date, bonus_per_share, current_isin
                FROM stock_corporate_actions WHERE user_id = :user
                """).param("user", user).query(Action.class).list().forEach(action -> {
                    byLegacy.put(action.legacyInstrumentId(), action);
                    byCurrent.put(action.currentInstrumentId(), action);
                });
        return new Actions(byLegacy, byCurrent);
    }
}
