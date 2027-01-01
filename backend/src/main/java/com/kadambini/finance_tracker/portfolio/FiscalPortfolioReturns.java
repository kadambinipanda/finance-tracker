package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Money;
import com.kadambini.finance_tracker.portfolio.InstrumentService.Exchange;
import com.kadambini.finance_tracker.portfolio.InstrumentService.HeldStock;
import com.kadambini.finance_tracker.portfolio.InstrumentService.Instrument;
import com.kadambini.finance_tracker.portfolio.InstrumentService.Type;
import com.kadambini.finance_tracker.portfolio.PriceProvider.Quote;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
class FiscalPortfolioReturns {
    record MissingPrice(long instrumentId, String code, Type type, LocalDate asOf) {}
    record Valuation(BigDecimal value, LocalDate earliestPriceDate, LocalDate latestPriceDate) {}
    record InstrumentGain(long instrumentId, String code, String name, Exchange exchange, BigDecimal realized,
                          BigDecimal unrealized, BigDecimal dividends, BigDecimal total) {}
    record GainBreakdown(BigDecimal realized, BigDecimal unrealized, BigDecimal dividends, List<InstrumentGain> investments) {}
    record Report(int year, LocalDate start, LocalDate end, Valuation opening, Valuation closing,
                  BigDecimal gain, BigDecimal xirrPercent, List<MissingPrice> missingPrices, GainBreakdown breakdown) {}
    record Refresh(Report report, boolean tryAgain) {}
    private record MarkedPositions(Valuation valuation, Map<Long, BigDecimal> values) {}

    private static final int QUOTE_LOOKBACK_DAYS = 7;
    private final PortfolioService portfolio;
    private final InstrumentService instruments;
    private final PriceHistory history;
    private final DalalOsQuotes feed;
    private final StockCorporateActions corporateActions;
    private final ReentrantLock refreshLock = new ReentrantLock();

    FiscalPortfolioReturns(PortfolioService portfolio, InstrumentService instruments, PriceHistory history, DalalOsQuotes feed,
                           StockCorporateActions corporateActions) {
        this.portfolio = portfolio;
        this.instruments = instruments;
        this.history = history;
        this.feed = feed;
        this.corporateActions = corporateActions;
    }

    Report report(long user, int year) {
        var today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        int currentYear = today.getMonthValue() < 4 ? today.getYear() - 1 : today.getYear();
        if (year < 1900 || year > currentYear) throw Api.invalid("Enter a financial year from 1900 through " + currentYear + ".");
        var start = LocalDate.of(year, 4, 1);
        var end = year == currentYear ? today : LocalDate.of(year + 1, 3, 31);

        var actions = corporateActions.forUser(user);
        var trades = portfolio.investmentsThrough(user, end, actions);
        var catalogue = instruments.byIds(trades.keySet());
        var openingUnits = new HashMap<Long, BigDecimal>();
        var closingUnits = new HashMap<Long, BigDecimal>();
        var periodTrades = new HashMap<Long, List<PortfolioMath.Trade>>();
        var flows = new ArrayList<Xirr.CashFlow>();
        trades.forEach((id, rows) -> {
            var all = PortfolioService.positionTrades(rows);
            var opening = PortfolioMath.position(all.stream().filter(trade -> trade.date().isBefore(start)).toList());
            var closing = PortfolioMath.position(all);
            if (opening.units().signum() > 0) openingUnits.put(id, opening.units());
            if (closing.units().signum() > 0) closingUnits.put(id, closing.units());
            var period = all.stream().filter(trade -> !trade.date().isBefore(start)).toList();
            if (opening.units().signum() > 0 || !period.isEmpty()) periodTrades.put(id, period);
            closing.flows().stream().filter(flow -> !flow.date().isBefore(start)).forEach(flows::add);
        });
        var missing = new ArrayList<MissingPrice>();
        var opening = valuation(user, start.minusDays(1), catalogue, openingUnits, missing, actions);
        var closing = valuation(user, end, catalogue, closingUnits, missing, actions);
        var investments = periodTrades.entrySet().stream().map(entry -> {
            var id = entry.getKey();
            var instrument = catalogue.get(id);
            var gain = PortfolioMath.periodGain(openingUnits.getOrDefault(id, BigDecimal.ZERO),
                    openingUnits.containsKey(id) ? opening.values().get(id) : Money.ZERO, entry.getValue(),
                    closingUnits.containsKey(id) ? closing.values().get(id) : Money.ZERO);
            return new InstrumentGain(id, instrument.code(), instrument.name(), instrument.exchange(),
                    gain.realized(), gain.unrealized(), gain.dividends(), gain.total());
        }).sorted(Comparator.comparing(InstrumentGain::total, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(InstrumentGain::code).thenComparingLong(InstrumentGain::instrumentId)).toList();
        var breakdown = new GainBreakdown(sum(investments, InstrumentGain::realized),
                sum(investments, InstrumentGain::unrealized), sum(investments, InstrumentGain::dividends), investments);
        if (!missing.isEmpty()) {
            return new Report(year, start, end, opening.valuation(), closing.valuation(), null, null, List.copyOf(missing), breakdown);
        }

        if (opening.valuation().value().signum() > 0) flows.add(new Xirr.CashFlow(start, opening.valuation().value().negate()));
        if (closing.valuation().value().signum() > 0) flows.add(new Xirr.CashFlow(end, closing.valuation().value()));
        var gain = flows.stream().map(Xirr.CashFlow::amount).reduce(Money.ZERO, BigDecimal::add);
        var rate = start.equals(end) ? null : portfolio.xirr(flows);
        return new Report(year, start, end, opening.valuation(), closing.valuation(), gain, rate, List.of(), breakdown);
    }

    private static BigDecimal sum(List<InstrumentGain> investments, Function<InstrumentGain, BigDecimal> field) {
        var total = Money.ZERO;
        for (var investment : investments) {
            var amount = field.apply(investment);
            if (amount == null) return null;
            total = total.add(amount);
        }
        return total;
    }

    private MarkedPositions valuation(long user, LocalDate asOf, Map<Long, Instrument> catalogue,
                                      Map<Long, BigDecimal> units, List<MissingPrice> missing,
                                      StockCorporateActions.Actions actions) {
        var positions = units.keySet().stream().map(catalogue::get).sorted(Comparator.comparing(Instrument::code)
                .thenComparingLong(Instrument::id)).toList();
        var quotes = portfolio.quotes(user, positions, asOf, actions);
        var values = new HashMap<Long, BigDecimal>();
        var dateFrom = asOf.minusDays(QUOTE_LOOKBACK_DAYS);
        var usedDates = new ArrayList<LocalDate>();
        for (var instrument : positions) {
            var quote = quotes.get(instrument.id());
            if (quote == null || quote.date().isBefore(dateFrom)) {
                missing.add(new MissingPrice(instrument.id(), instrument.code(), instrument.type(), asOf));
            } else {
                usedDates.add(quote.date());
                values.put(instrument.id(), Money.round(units.get(instrument.id()).multiply(quote.price())));
            }
        }
        var value = values.size() == positions.size() ? values.values().stream().reduce(Money.ZERO, BigDecimal::add) : null;
        return new MarkedPositions(new Valuation(value,
                usedDates.stream().min(LocalDate::compareTo).orElse(null),
                usedDates.stream().max(LocalDate::compareTo).orElse(null)), values);
    }

    Refresh refresh(long user, int year) {
        if (!feed.configured()) throw Api.invalid("Set DALALOS_API_KEY on the server to fetch historical stock prices.");
        if (!refreshLock.tryLock()) throw Api.conflict("A historical price fetch is already running. Try again shortly.");
        var fetched = new ArrayList<Quote>();
        boolean tryAgain = false;
        try {
            var actions = corporateActions.forUser(user);
            var pending = report(user, year).missingPrices().stream().filter(gap -> gap.type() == Type.STOCK)
                    .collect(Collectors.groupingBy(MissingPrice::asOf));
            var deadline = Instant.now().plusSeconds(35);
            fetch:
            for (var asOf : pending.keySet().stream().sorted().toList()) {
                var ids = pending.get(asOf).stream().map(gap -> {
                    var action = actions.byCurrent().get(gap.instrumentId());
                    return action != null && action.beforeSplit(asOf) ? action.legacyInstrumentId() : gap.instrumentId();
                }).collect(Collectors.toSet());
                List<HeldStock> stocks = instruments.heldStocks(user, asOf);
                for (var stock : stocks) {
                    if (!ids.contains(stock.id())) continue;
                    if (Instant.now().isAfter(deadline)) {
                        tryAgain = true;
                        break fetch;
                    }
                    feed.historicalClose(stock, asOf.minusDays(QUOTE_LOOKBACK_DAYS), asOf).ifPresent(fetched::add);
                }
            }
        } catch (DalalOsQuotes.RateLimited limited) {
            tryAgain = true;
        } catch (IOException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not finish fetching historical stock prices.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The historical price fetch was interrupted.", exception);
        } finally {
            try {
                if (!fetched.isEmpty()) history.save(fetched);
            } finally {
                refreshLock.unlock();
            }
        }
        return new Refresh(report(user, year), tryAgain);
    }
}
