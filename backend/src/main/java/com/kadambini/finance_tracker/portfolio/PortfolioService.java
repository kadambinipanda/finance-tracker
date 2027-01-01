package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Fingerprint;
import com.kadambini.finance_tracker.common.Money;
import com.kadambini.finance_tracker.common.UserWriteLock;
import jakarta.validation.constraints.NotNull;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class PortfolioService {
    public record Input(@NotNull Long instrumentId, @NotNull PortfolioMath.Side type, @NotNull BigDecimal units,
                        @NotNull BigDecimal price, @NotNull BigDecimal fees, @NotNull LocalDate date,
                        String stockIsin, InstrumentService.Exchange executionExchange) {
        public Input withInstrument(long id) {
            return new Input(id, type, units, price, fees, date, stockIsin, executionExchange);
        }
    }

    public record Investment(long id, long instrumentId, PortfolioMath.Side type, BigDecimal units,
                             BigDecimal price, BigDecimal fees, LocalDate date) {}

    public record Holding(InstrumentService.Instrument instrument, BigDecimal units, BigDecimal averageCost,
                          BigDecimal costBasis, BigDecimal invested, BigDecimal currentPrice, LocalDate priceDate,
                          BigDecimal currentValue, BigDecimal absoluteReturn, BigDecimal absoluteReturnPercent,
                          BigDecimal xirrPercent) {}

    public record Summary(BigDecimal invested, BigDecimal currentValue, BigDecimal absoluteReturn,
                          BigDecimal absoluteReturnPercent, BigDecimal xirrPercent, int missingPrices) {}

    record TaxTrade(long id, long instrumentId, String broker, PortfolioMath.Side type, BigDecimal units,
                    BigDecimal price, BigDecimal fees, LocalDate date, Long intradaySaleId) {
        TaxTrade(long id, long instrumentId, String broker, PortfolioMath.Side type, BigDecimal units,
                 BigDecimal price, BigDecimal fees, LocalDate date) {
            this(id, instrumentId, broker, type, units, price, fees, date, null);
        }

        PortfolioMath.Trade trade() {
            return new PortfolioMath.Trade(type, units, price, fees, date);
        }
    }

    public record Target(@NotNull InstrumentService.AssetClass assetClass, @NotNull BigDecimal targetPercent,
                         @NotNull BigDecimal driftThreshold) {}

    private record Report(List<Holding> holdings, Summary summary) {}

    private static final String COLUMNS = "id, instrument_id, type, units, price, fees, txn_date AS date";
    private static final String INTRADAY_JOINS = """
            LEFT JOIN stock_intraday_matches buy_match ON buy_match.user_id = t.user_id AND buy_match.purchase_id = t.id
            LEFT JOIN stock_intraday_matches sell_match ON sell_match.user_id = t.user_id AND sell_match.sale_id = t.id
            """;
    private final JdbcClient db;
    private final UserWriteLock lock;
    private final InstrumentService instruments;
    private final List<PriceProvider> prices;
    private final StockCorporateActions corporateActions;

    PortfolioService(JdbcClient db, UserWriteLock lock, InstrumentService instruments, List<PriceProvider> prices,
                     StockCorporateActions corporateActions) {
        this.db = db;
        this.lock = lock;
        this.instruments = instruments;
        this.prices = prices;
        this.corporateActions = corporateActions;
    }

    @Transactional
    public Investment add(long user, Input input) {
        lock.acquire(user);
        instruments.require(input.instrumentId());
        validateTrades(user, List.of(input));
        return insert(user, input, null, fingerprint(input));
    }

    public Input normalize(Input input) {
        if (input.type() == PortfolioMath.Side.INTRADAY) {
            throw Api.invalid("Record the original buy and sell trades.");
        }
        if (input.date().isAfter(LocalDate.now(ZoneOffset.UTC)) || input.date().getYear() < 1900
                || input.units().signum() <= 0 || input.units().scale() > 6
                || input.units().compareTo(new BigDecimal("10000000000000")) >= 0) {
            throw Api.invalid("Use a valid past or current date and positive units with up to 6 decimal places.");
        }
        var price = input.price().stripTrailingZeros();
        if (price.signum() <= 0 || price.scale() > 6 || price.compareTo(new BigDecimal("1000000000000000")) >= 0) {
            throw Api.invalid("Use a positive trade price with up to 15 whole digits and 6 decimal places.");
        }
        // Keep the original fingerprint for prices already accepted before the precision change.
        price = price.setScale(Math.max(4, price.scale()));
        var fees = Money.signed(input.fees());
        if (fees.signum() < 0 || (input.type() == PortfolioMath.Side.SELL || input.type() == PortfolioMath.Side.DIVIDEND)
                && fees.compareTo(input.units().multiply(price)) > 0) {
            throw Api.invalid("Fees must be nonnegative and cannot exceed sale or dividend proceeds.");
        }
        if (Money.round(input.units().multiply(price)).signum() == 0) {
            throw Api.invalid("The transaction value rounds to zero.");
        }
        return new Input(input.instrumentId(), input.type(), input.units().setScale(6), price, fees, input.date(),
                input.stockIsin(), input.executionExchange());
    }

    public String fingerprint(Input input) {
        var value = normalize(input);
        return Fingerprint.of(value.instrumentId(), value.type(), value.date(),
                value.units().toPlainString(), value.price().toPlainString(), value.fees().toPlainString());
    }

    public Set<String> existingHashes(long user, Collection<String> hashes) {
        if (hashes.isEmpty()) {
            return Set.of();
        }
        return db.sql("""
                SELECT DISTINCT dedupe_hash FROM investment_transactions
                WHERE user_id = :user AND dedupe_hash IN (:hashes)
                """).param("user", user).param("hashes", hashes).query(String.class).set();
    }

    public void validateTrades(long user, List<Input> inputs) {
        if (inputs.isEmpty()) {
            return;
        }
        var actions = corporateActions.forUser(user);
        var ids = actions.relatedIds(inputs.stream().map(Input::instrumentId).toList());
        var cutoff = LocalDate.now(ZoneOffset.UTC);
        var trades = new ArrayList<>(readTrades(user, cutoff, ids));
        inputs.stream().map(this::normalize).map(input -> new TaxTrade(Long.MAX_VALUE, input.instrumentId(),
                "MANUAL", input.type(), input.units(), input.price(), input.fees(), input.date())).forEach(trades::add);
        var grouped = actions.normalize(trades, cutoff).stream()
                .sorted(Comparator.comparing(TaxTrade::date).thenComparingLong(TaxTrade::id))
                .collect(Collectors.groupingBy(TaxTrade::instrumentId));
        for (var rows : grouped.values()) {
            try {
                PortfolioMath.position(positionTrades(rows));
            } catch (IllegalArgumentException exception) {
                throw Api.conflict(exception.getMessage());
            }
        }
    }

    public Investment insert(long user, Input input, Long batch, String hash) {
        var value = normalize(input);
        return db.sql("""
                INSERT INTO investment_transactions (user_id, instrument_id, type, units, price, fees,
                    txn_date, dedupe_hash, import_batch_id, stock_isin, execution_exchange)
                VALUES (:user, :instrument, :type, :units, :price, :fees, :date, :hash, :batch, :isin, :exchange)
                RETURNING
                """ + COLUMNS).param("user", user).param("instrument", value.instrumentId())
                .param("type", value.type().name()).param("units", value.units()).param("price", value.price())
                .param("fees", value.fees()).param("date", value.date()).param("hash", hash).param("batch", batch)
                .param("isin", value.stockIsin())
                .param("exchange", value.executionExchange() == null ? null : value.executionExchange().name())
                .query(Investment.class).single();
    }

    Api.Page<Holding> holdings(long user, int page, int size) {
        int offset = Api.Page.offset(page, size);
        var holdings = report(user, true).holdings();
        return new Api.Page<>(holdings.stream().skip(offset).limit(size).toList(), page, size, holdings.size());
    }

    public Summary summary(long user, boolean calculateReturns) {
        return report(user, calculateReturns).summary();
    }

    List<TaxTrade> taxTrades(long user, LocalDate start, LocalDate end) {
        var actions = corporateActions.forUser(user);
        var rows = db.sql("""
                WITH sold AS (
                    SELECT DISTINCT COALESCE(a.current_instrument_id, t.instrument_id) AS instrument_id
                    FROM investment_transactions t LEFT JOIN stock_corporate_actions a
                      ON a.user_id = t.user_id AND a.legacy_instrument_id = t.instrument_id
                    WHERE t.user_id = :user AND t.type = 'SELL' AND t.txn_date >= :start AND t.txn_date < :end
                )
                SELECT t.id, t.instrument_id, COALESCE(b.source, 'MANUAL') AS broker, t.type, t.units, t.price,
                    t.fees, t.txn_date AS date, COALESCE(buy_match.sale_id, sell_match.sale_id) AS intraday_sale_id
                FROM investment_transactions t LEFT JOIN stock_corporate_actions a
                  ON a.user_id = t.user_id AND a.legacy_instrument_id = t.instrument_id
                LEFT JOIN sold s ON s.instrument_id = COALESCE(a.current_instrument_id, t.instrument_id)
                LEFT JOIN import_batches b ON b.id = t.import_batch_id AND b.user_id = t.user_id
                """ + INTRADAY_JOINS + """
                WHERE t.user_id = :user AND t.txn_date < :end AND
                    ((t.type <> 'DIVIDEND' AND s.instrument_id IS NOT NULL) OR (t.type = 'DIVIDEND' AND t.txn_date >= :start))
                ORDER BY t.txn_date, t.id
                """).param("user", user).param("start", start).param("end", end).query(TaxTrade.class).list();
        return actions.normalize(rows, end.minusDays(1));
    }

    public Set<Long> ownedInstruments(long user, Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        return db.sql("""
                SELECT DISTINCT instrument_id FROM investment_transactions
                WHERE user_id = :user AND instrument_id IN (:ids)
                """).param("user", user).param("ids", ids).query(Long.class).set();
    }
    public Map<Long, BigDecimal> holdingValues(long user, Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        var actions = corporateActions.forUser(user);
        if (ids.stream().anyMatch(id -> actions.byLegacy().containsKey(id) || actions.byCurrent().containsKey(id))) {
            var today = LocalDate.now(ZoneOffset.UTC);
            var holdings = actions.normalize(readTrades(user, today, actions.relatedIds(ids)), today).stream()
                    .collect(Collectors.groupingBy(TaxTrade::instrumentId));
            var quotes = quotes(user, instruments.byIds(holdings.keySet()).values(), today, actions);
            var values = new LinkedHashMap<Long, BigDecimal>();
            for (long requested : ids) {
                var canonical = actions.canonicalId(requested);
                if ((canonical != requested && ids.contains(canonical)) || !quotes.containsKey(canonical)
                        || !holdings.containsKey(canonical)) continue;
                var units = PortfolioMath.position(positionTrades(holdings.get(canonical))).units();
                if (units.signum() > 0) values.put(requested, Money.round(units.multiply(quotes.get(canonical).price())));
            }
            return values;
        }
        var holdings = db.sql("""
                SELECT instrument_id, SUM(CASE WHEN type IN ('BUY','SIP') THEN units
                  WHEN type = 'SELL' THEN -units ELSE 0 END) AS units
                FROM investment_transactions WHERE user_id = :user AND instrument_id IN (:ids)
                GROUP BY instrument_id HAVING SUM(CASE WHEN type IN ('BUY','SIP') THEN units
                  WHEN type = 'SELL' THEN -units ELSE 0 END) > 0
                """).param("user", user).param("ids", ids).query(
                (row, index) -> Map.entry(row.getLong("instrument_id"), row.getBigDecimal("units")))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        var quotes = quotes(user, instruments.byIds(holdings.keySet()).values(), LocalDate.now(ZoneOffset.UTC), actions);
        return holdings.entrySet().stream().filter(entry -> quotes.containsKey(entry.getKey()))
                .collect(Collectors.toMap(Map.Entry::getKey,
                        entry -> Money.round(entry.getValue().multiply(quotes.get(entry.getKey()).price()))));
    }

    private List<TaxTrade> readTrades(long user, LocalDate cutoff, Collection<Long> ids) {
        var sql = """
                SELECT t.id, t.instrument_id, COALESCE(b.source, 'MANUAL') AS broker, t.type, t.units,
                       t.price, t.fees, t.txn_date AS date, COALESCE(buy_match.sale_id, sell_match.sale_id) AS intraday_sale_id
                FROM investment_transactions t
                LEFT JOIN import_batches b ON b.id = t.import_batch_id AND b.user_id = t.user_id
                """ + INTRADAY_JOINS + """
                WHERE t.user_id = :user AND t.txn_date <= :cutoff
                """ + (ids == null ? "" : " AND t.instrument_id IN (:ids)") + " ORDER BY t.txn_date, t.id";
        var query = db.sql(sql).param("user", user).param("cutoff", cutoff);
        if (ids != null) query.param("ids", ids);
        return query.query(TaxTrade.class).list();
    }

    Map<Long, List<TaxTrade>> investmentsThrough(long user, LocalDate cutoff, StockCorporateActions.Actions actions) {
        return actions.normalize(readTrades(user, cutoff, null), cutoff).stream()
                .collect(Collectors.groupingBy(TaxTrade::instrumentId, TreeMap::new, Collectors.toList()));
    }

    static Map<Long, TaxTrade> intradayPurchases(List<TaxTrade> trades) {
        return trades.stream().filter(trade -> trade.intradaySaleId() != null && trade.type() == PortfolioMath.Side.BUY)
                .collect(Collectors.toMap(TaxTrade::intradaySaleId, Function.identity()));
    }

    static List<PortfolioMath.Trade> positionTrades(List<TaxTrade> trades) {
        var intradayBuys = intradayPurchases(trades);
        var positions = new ArrayList<PortfolioMath.Trade>();
        for (var trade : trades) {
            if (!intradayBuys.containsKey(trade.intradaySaleId())) {
                positions.add(trade.trade());
            } else if (trade.type() == PortfolioMath.Side.SELL) {
                var buy = intradayBuys.get(trade.id());
                var expenses = buy.units().multiply(buy.price()).add(buy.fees()).add(trade.fees());
                positions.add(new PortfolioMath.Trade(PortfolioMath.Side.INTRADAY, trade.units(), trade.price(), expenses, trade.date()));
            }
        }
        return positions;
    }

    private Report report(long user, boolean calculateReturns) {
        var today = LocalDate.now(ZoneOffset.UTC);
        var actions = corporateActions.forUser(user);
        var trades = investmentsThrough(user, today, actions);
        var catalogue = instruments.byIds(trades.keySet());
        var quotes = quotes(user, catalogue.values(), today, actions);
        var holdings = new ArrayList<Holding>();
        var flows = new ArrayList<Xirr.CashFlow>();
        BigDecimal invested = Money.ZERO;
        BigDecimal current = Money.ZERO;
        BigDecimal received = Money.ZERO;
        int missingPrices = 0;
        for (var entry : trades.entrySet()) {
            var instrument = catalogue.get(entry.getKey());
            var position = PortfolioMath.position(positionTrades(entry.getValue()),
                    actions.byCurrent().containsKey(instrument.id()));
            var quote = quotes.get(instrument.id());
            var value = position.units().signum() == 0 ? Money.ZERO
                    : quote == null ? null : Money.round(position.units().multiply(quote.price()));
            var profit = value == null ? null : value.add(position.cashReceived()).subtract(position.totalBought());
            var individualFlows = new ArrayList<>(position.flows());
            if (value == null) {
                missingPrices++;
            } else {
                current = current.add(value);
                if (value.signum() > 0) {
                    individualFlows.add(new Xirr.CashFlow(today, value));
                }
            }

            invested = invested.add(position.totalBought());
            received = received.add(position.cashReceived());
            flows.addAll(individualFlows);
            var rate = calculateReturns && value != null ? xirr(individualFlows) : null;
            holdings.add(new Holding(instrument, position.units(), position.averageCost(), position.costBasis(),
                    position.totalBought(), quote == null ? null : quote.price(), quote == null ? null : quote.date(),
                    value, profit, profit == null ? null : PortfolioMath.percent(profit, position.totalBought()), rate));
        }
        var profit = missingPrices == 0 ? current.add(received).subtract(invested) : null;
        return new Report(List.copyOf(holdings), new Summary(invested, current, profit,
                profit == null ? null : PortfolioMath.percent(profit, invested),
                calculateReturns && missingPrices == 0 ? xirr(flows) : null, missingPrices));
    }

    Map<Long, PriceProvider.Quote> quotes(long user, Collection<InstrumentService.Instrument> catalogue,
                                         LocalDate today, StockCorporateActions.Actions actions) {
        var historical = new LinkedHashMap<Long, StockCorporateActions.Action>();
        var result = prices.stream().flatMap(provider -> {
            var ids = catalogue.stream().filter(item -> item.type() == provider.type()).map(item -> {
                var action = actions.byCurrent().get(item.id());
                if (action == null || !action.beforeSplit(today)) return item.id();
                historical.put(action.legacyInstrumentId(), action);
                return action.legacyInstrumentId();
            }).toList();
            return ids.isEmpty() ? java.util.stream.Stream.<PriceProvider.Quote>empty()
                    : provider.latest(user, ids, today).stream();
        }).collect(Collectors.toMap(PriceProvider.Quote::instrumentId, Function.identity()));
        historical.forEach((legacyId, action) -> {
            var quote = result.remove(legacyId);
            if (quote != null) {
                result.put(action.currentInstrumentId(), new PriceProvider.Quote(action.currentInstrumentId(),
                        quote.date(), quote.price().divide(action.splitRatio(), MathContext.DECIMAL128)));
            }
        });
        catalogue.forEach(instrument -> {
            var action = actions.byCurrent().get(instrument.id());
            var quote = result.get(instrument.id());
            if (action != null && quote != null && action.splitRatio().compareTo(BigDecimal.ONE) != 0
                    && !action.beforeSplit(today) && action.beforeSplit(quote.date())) {
                result.remove(instrument.id());
            }
        });
        return result;
    }

    BigDecimal xirr(List<Xirr.CashFlow> flows) {
        return Xirr.calculate(flows).map(rate -> rate.movePointRight(2).setScale(2, RoundingMode.HALF_UP)).orElse(null);
    }

    List<RebalancePlan.Weight> allocation(long user) {
        return RebalancePlan.allocation(values(report(user, false)), targets(user));
    }

    List<RebalancePlan.Suggestion> rebalance(long user, BigDecimal amount) {
        var report = report(user, false);
        if (report.summary().missingPrices() > 0) {
            throw Api.conflict("Add prices for all open holdings before rebalancing.");
        }
        return RebalancePlan.suggest(values(report), targets(user), amount == null ? null : Money.positive(amount));
    }

    private Map<String, BigDecimal> values(Report report) {
        return report.holdings().stream().filter(holding -> holding.currentValue() != null && holding.units().signum() > 0)
                .collect(Collectors.toMap(holding -> holding.instrument().assetClass().name(), Holding::currentValue,
                        BigDecimal::add));
    }

    List<RebalancePlan.Target> targets(long user) {
        return db.sql("""
                SELECT asset_class, target_percent, drift_threshold FROM target_allocations
                WHERE user_id = :user ORDER BY asset_class
                """).param("user", user).query(RebalancePlan.Target.class).list();
    }

    @Transactional
    public List<RebalancePlan.Target> setTargets(long user, List<Target> targets) {
        if (targets.stream().map(Target::assetClass).distinct().count() != targets.size()
                || !targets.isEmpty() && targets.stream().map(Target::targetPercent).reduce(BigDecimal.ZERO, BigDecimal::add)
                        .compareTo(BigDecimal.valueOf(100)) != 0) {
            throw Api.invalid("Use each asset class once and set target percentages that total 100.");
        }
        lock.acquire(user);
        db.sql("DELETE FROM target_allocations WHERE user_id = :user").param("user", user).update();
        for (var target : targets) {
            db.sql("""
                    INSERT INTO target_allocations (user_id, asset_class, target_percent, drift_threshold)
                    VALUES (:user, :class, :target, :threshold)
                    """).param("user", user).param("class", target.assetClass().name())
                    .param("target", percentage(target.targetPercent())).param("threshold", percentage(target.driftThreshold()))
                    .update();
        }
        return targets(user);
    }

    private BigDecimal percentage(BigDecimal percent) {
        if (percent.signum() < 0 || percent.compareTo(BigDecimal.valueOf(100)) > 0 || percent.scale() > 4) {
            throw Api.invalid("Percentages must be between 0 and 100 with up to 4 decimal places.");
        }
        return percent;
    }
}
