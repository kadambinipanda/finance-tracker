package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Fingerprint;
import com.kadambini.finance_tracker.common.UserWriteLock;
import com.kadambini.finance_tracker.imports.ZerodhaEvidence;
import com.kadambini.finance_tracker.portfolio.PortfolioMath.Side;
import com.kadambini.finance_tracker.portfolio.PortfolioService.TaxTrade;
import com.kadambini.finance_tracker.portfolio.StockCorporateActions.Action;
import com.kadambini.finance_tracker.portfolio.StockCorporateActions.Actions;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
class PortfolioReconciliation {
    enum State { READY, MATCHED, REVIEW }
    record Row(String symbol, LocalDate date, State state, String message, String sourceUrl) {}
    record Preview(ZerodhaEvidence.Kind kind, LocalDate asOf, String revision, int ready, List<Row> rows) {}
    record Applied(int corporateActions, int intradayMatches) {}

    private record Reference(String previousIsin, String currentIsin, LocalDate effectiveDate, BigDecimal splitRatio,
                             LocalDate bonusDate, BigDecimal bonusPerShare, String sourceUrl) {}
    private record Execution(long id, long instrumentId, String code, String isin, String broker, Side type,
                             LocalDate date, BigDecimal units, BigDecimal price, BigDecimal fees, Long intradaySaleId) {
        TaxTrade trade() {
            return new TaxTrade(id, instrumentId, broker, type, units, price, fees, date, intradaySaleId);
        }

        boolean matches(Side side, BigDecimal quantity, BigDecimal gross) {
            return type == side && units.compareTo(quantity) == 0
                    && units.multiply(price).setScale(2, RoundingMode.HALF_UP).compareTo(gross) == 0;
        }
    }
    private record Pair(long buy, long sale) {}
    private record Candidate(Row row, Action action, Pair pair) {}
    private record Plan(ZerodhaEvidence.Report report, List<Candidate> candidates, String revision) {
        Preview preview() {
            return new Preview(report.kind(), report.asOf(), revision,
                    (int) candidates.stream().filter(candidate -> candidate.row().state() == State.READY).count(),
                    candidates.stream().map(Candidate::row).toList());
        }
    }

    private static final String ZERODHA = "ZERODHA";
    private static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Kolkata");
    private final JdbcClient db;
    private final UserWriteLock lock;
    private final StockCorporateActions corporateActions;

    PortfolioReconciliation(JdbcClient db, UserWriteLock lock, StockCorporateActions corporateActions) {
        this.db = db;
        this.lock = lock;
        this.corporateActions = corporateActions;
    }

    @Transactional(readOnly = true)
    Preview preview(long user, ZerodhaEvidence.Report report) {
        return plan(user, report).preview();
    }

    @Transactional
    Applied apply(long user, ZerodhaEvidence.Report report, String revision) {
        lock.acquire(user);
        var plan = plan(user, report);
        if (!plan.revision().equals(revision)) {
            throw Api.conflict("The matching results changed. Review the workbook again before applying.");
        }
        int actions = 0;
        int matches = 0;
        for (var candidate : plan.candidates()) {
            var action = candidate.action();
            var pair = candidate.pair();
            if (action != null) {
                db.sql("""
                        INSERT INTO stock_corporate_actions
                        (user_id, legacy_instrument_id, current_instrument_id, effective_date,
                         split_ratio, bonus_date, bonus_per_share, current_isin)
                        VALUES (:user, :legacy, :current, :effective, :ratio, :bonusDate, :bonus, :isin)
                        """).param("user", user).param("legacy", action.legacyInstrumentId())
                        .param("current", action.currentInstrumentId()).param("effective", action.effectiveDate())
                        .param("ratio", action.splitRatio()).param("bonusDate", action.bonusDate())
                        .param("bonus", action.bonusPerShare()).param("isin", action.currentIsin()).update();
                actions++;
            }
            if (pair != null) {
                db.sql("""
                        INSERT INTO stock_intraday_matches (user_id, purchase_id, sale_id) VALUES (:user, :buy, :sale)
                        """).param("user", user).param("buy", pair.buy()).param("sale", pair.sale()).update();
                matches++;
            }
        }
        return new Applied(actions, matches);
    }

    private Plan plan(long user, ZerodhaEvidence.Report report) {
        var today = LocalDate.now(MARKET_ZONE);
        var candidates = report.kind() == ZerodhaEvidence.Kind.TAX_PNL ? intraday(user, report, today) : holdings(user, report, today);
        return new Plan(report, candidates, Fingerprint.of(user, report, candidates));
    }

    private List<Candidate> intraday(long user, ZerodhaEvidence.Report report, LocalDate today) {
        if (report.intraday().isEmpty()) return List.of();
        var isins = report.intraday().stream().map(ZerodhaEvidence.Intraday::isin).collect(Collectors.toSet());
        var days = report.intraday().stream().map(ZerodhaEvidence.Intraday::sold).collect(Collectors.toSet());
        var rows = executions(user, today, isins, Set.of(), days);
        var bySecurity = rows.stream().collect(Collectors.groupingBy(Execution::isin));
        var results = report.intraday().stream().map(line ->
                matchIntraday(line, bySecurity.getOrDefault(line.isin(), List.of()), today)).toList();
        var uses = new HashMap<Long, Integer>();
        results.stream().map(Candidate::pair).filter(Objects::nonNull).forEach(pair -> {
            uses.merge(pair.buy(), 1, Integer::sum);
            uses.merge(pair.sale(), 1, Integer::sum);
        });
        return results.stream().map(candidate -> {
            var pair = candidate.pair();
            return pair != null && (uses.get(pair.buy()) > 1 || uses.get(pair.sale()) > 1)
                    ? review(candidate.row().symbol(), candidate.row().date(), "More than one report row matches these executions.")
                    : candidate;
        }).toList();
    }

    private Candidate matchIntraday(ZerodhaEvidence.Intraday line, List<Execution> rows, LocalDate today) {
        if (!line.bought().equals(line.sold()) || line.sold().isAfter(today) || line.units().signum() <= 0) {
            return review(line.symbol(), line.sold(), "The row does not identify a completed same-day trade.");
        }
        var trades = rows.stream().filter(row -> row.date().equals(line.sold()) && row.broker().equals(ZERODHA)).toList();
        var buys = trades.stream().filter(row -> row.matches(Side.BUY, line.units(), line.buyValue())).toList();
        var sells = trades.stream().filter(row -> row.matches(Side.SELL, line.units(), line.sellValue())).toList();
        if (buys.size() != 1 || sells.size() != 1 || buys.getFirst().instrumentId() != sells.getFirst().instrumentId()) {
            return review(line.symbol(), line.sold(), "No unique buy and sell match. Check the imported equity tradebook for that day.");
        }
        var buy = buys.getFirst();
        var sale = sells.getFirst();
        if (Objects.equals(buy.intradaySaleId(), sale.id()) && Objects.equals(sale.intradaySaleId(), sale.id())) {
            return matched(line.symbol(), line.sold(), "Already recorded as intraday.");
        }
        if (buy.intradaySaleId() != null || sale.intradaySaleId() != null) {
            return review(line.symbol(), line.sold(), "One of these trades is already matched to a different execution.");
        }
        return new Candidate(new Row(line.symbol(), line.sold(), State.READY,
                "Matched one buy and one sell from the Zerodha intraday section.", null), null, new Pair(buy.id(), sale.id()));
    }

    private List<Candidate> holdings(long user, ZerodhaEvidence.Report report, LocalDate today) {
        if (report.asOf().isAfter(today)) throw Api.invalid("Use a holdings statement dated today or earlier.");
        if (report.holdings().isEmpty()) return List.of();
        var currentIsins = report.holdings().stream().map(ZerodhaEvidence.Holding::isin).collect(Collectors.toSet());
        var references = db.sql("""
                SELECT previous_isin, current_isin, effective_date, split_ratio, bonus_date, bonus_per_share, source_url
                FROM stock_corporate_action_catalogue WHERE current_isin IN (:isins)
                    AND effective_date <= :date AND (bonus_date IS NULL OR bonus_date <= :date)
                ORDER BY effective_date
                """).param("isins", currentIsins).param("date", report.asOf()).query(Reference.class).list().stream()
                .collect(Collectors.groupingBy(Reference::currentIsin));
        var isins = new HashSet<>(currentIsins);
        references.values().forEach(list -> list.forEach(reference -> isins.add(reference.previousIsin())));
        var symbols = report.holdings().stream().map(ZerodhaEvidence.Holding::symbol).collect(Collectors.toSet());
        var rows = executions(user, today, isins, symbols, Set.of());
        var existing = corporateActions.forUser(user);
        var repeated = report.holdings().stream().collect(Collectors.groupingBy(ZerodhaEvidence.Holding::isin, Collectors.counting()));
        return report.holdings().stream().map(line -> repeated.get(line.isin()) > 1
                ? review(line.symbol(), report.asOf(), "This security appears more than once in the holdings statement.")
                : matchHolding(line, report.asOf(), today, rows, existing, references.getOrDefault(line.isin(), List.of())))
                .toList();
    }

    private Candidate matchHolding(ZerodhaEvidence.Holding line, LocalDate date, LocalDate today, List<Execution> executions,
                                   Actions existing, List<Reference> references) {
        if (line.restricted()) return review(line.symbol(), date, "Check the pledged or discrepant quantities in Zerodha.");
        var trades = executions.stream().filter(row -> row.broker().equals(ZERODHA))
                .filter(row -> line.isin().equals(row.isin()) || line.symbol().equals(row.code())
                        || references.stream().anyMatch(reference -> reference.previousIsin().equals(row.isin())))
                .toList();
        if (trades.isEmpty()) return review(line.symbol(), date, "Import this security's Zerodha tradebook history first.");
        var recorded = position(trades, date, existing);
        if (recorded != null && recorded.units().compareTo(line.units()) == 0) {
            return matched(line.symbol(), date, "The recorded quantity matches the holdings statement.");
        }
        if (references.size() != 1) {
            return review(line.symbol(), date, "The quantity differs. No single verified corporate action explains it.");
        }
        var reference = references.getFirst();
        var before = trades.stream().filter(trade -> trade.date().isBefore(reference.effectiveDate())).toList();
        var after = trades.stream().filter(trade -> !trade.date().isBefore(reference.effectiveDate())).toList();
        var legacy = instrumentIds(before);
        var current = instrumentIds(after);
        if (legacy.size() != 1 || current.size() > 1
                || before.stream().anyMatch(trade -> !reference.previousIsin().equals(trade.isin()))
                || after.stream().anyMatch(trade -> !reference.currentIsin().equals(trade.isin()))) {
            return review(line.symbol(), date, "The imported security identifiers or pre-action trades need review.");
        }
        long oldId = legacy.iterator().next();
        long newId = current.isEmpty() ? oldId : current.iterator().next();
        if (touches(existing, oldId) || touches(existing, newId)
                || executions.stream().anyMatch(row -> (row.instrumentId() == oldId || row.instrumentId() == newId)
                        && !row.broker().equals(ZERODHA))) {
            return review(line.symbol(), date, "An existing adjustment or trades from another account need review.");
        }
        var action = new Action(oldId, newId, reference.effectiveDate(), reference.splitRatio(), reference.bonusDate(),
                reference.bonusPerShare(), reference.currentIsin());
        var proposed = new Actions(Map.of(oldId, action), Map.of(newId, action));
        var adjusted = position(trades, date, proposed);
        if (adjusted == null || adjusted.units().compareTo(line.units()) != 0 || line.averageCost().signum() <= 0
                || adjusted.averageCost().subtract(line.averageCost()).abs().compareTo(new BigDecimal("0.01")) > 0
                || position(trades, today, proposed) == null) {
            return review(line.symbol(), date, "The verified action does not reconcile the quantity and average cost. Check for missing trades.");
        }
        return new Candidate(new Row(line.symbol(), date, State.READY,
                "The verified corporate action reconciles to " + line.units().toPlainString() + " shares.", reference.sourceUrl()),
                action, null);
    }

    private static PortfolioMath.Position position(List<Execution> rows, LocalDate date, Actions actions) {
        var trades = rows.stream().filter(row -> !row.date().isAfter(date)).map(Execution::trade).toList();
        try {
            return PortfolioMath.position(PortfolioService.positionTrades(actions.normalize(trades, date)), true);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static Set<Long> instrumentIds(List<Execution> rows) {
        return rows.stream().map(Execution::instrumentId).collect(Collectors.toSet());
    }

    private static boolean touches(Actions existing, long instrumentId) {
        return existing.byLegacy().containsKey(instrumentId) || existing.byCurrent().containsKey(instrumentId);
    }

    private List<Execution> executions(long user, LocalDate today, Collection<String> isins, Collection<String> symbols,
                                       Collection<LocalDate> dates) {
        var scope = symbols.isEmpty() ? " AND t.stock_isin IN (:isins) AND t.txn_date IN (:dates)"
                : " AND (t.stock_isin IN (:isins) OR i.code IN (:symbols))";
        var query = db.sql("""
                SELECT t.id, t.instrument_id, i.code, t.stock_isin AS isin, COALESCE(b.source, 'MANUAL') AS broker,
                       t.type, t.txn_date AS date, t.units, t.price, t.fees,
                       COALESCE(x.sale_id, y.sale_id) AS intraday_sale_id
                FROM investment_transactions t JOIN instruments i ON i.id = t.instrument_id
                LEFT JOIN import_batches b ON b.id = t.import_batch_id AND b.user_id = t.user_id
                LEFT JOIN stock_intraday_matches x ON x.user_id = t.user_id AND x.purchase_id = t.id
                LEFT JOIN stock_intraday_matches y ON y.user_id = t.user_id AND y.sale_id = t.id
                WHERE t.user_id = :user AND i.type = 'STOCK' AND t.type IN ('BUY','SIP','SELL')
                    AND t.txn_date <= :today
                """ + scope + " ORDER BY t.txn_date, t.id")
                .param("user", user).param("today", today).param("isins", isins);
        if (symbols.isEmpty()) query.param("dates", dates);
        else query.param("symbols", symbols);
        return query.query(Execution.class).list();
    }

    private static Candidate review(String symbol, LocalDate date, String message) {
        return new Candidate(new Row(symbol, date, State.REVIEW, message, null), null, null);
    }

    private static Candidate matched(String symbol, LocalDate date, String message) {
        return new Candidate(new Row(symbol, date, State.MATCHED, message, null), null, null);
    }
}
