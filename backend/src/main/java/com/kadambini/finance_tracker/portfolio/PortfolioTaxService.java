package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Money;
import com.kadambini.finance_tracker.portfolio.PortfolioService.TaxTrade;
import jakarta.validation.constraints.NotNull;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
class PortfolioTaxService {
    enum Regime { NEW, OLD_UNDER_60, OLD_60_TO_79, OLD_80_OR_OVER }
    enum Term { SHORT_TERM, LONG_TERM, INTRADAY, REVIEW }

    record EstimateInput(int year, @NotNull Regime regime, @NotNull BigDecimal otherTaxableIncome,
                         BigDecimal additionalDividends, BigDecimal taxWithheld, boolean confirmed) {}
    record SaleLot(long saleId, long purchaseId, long instrumentId, String instrument, String broker, LocalDate bought,
                   LocalDate sold, BigDecimal units, BigDecimal proceeds, BigDecimal cost, BigDecimal gain, Term term) {}
    record GainContribution(long instrumentId, String instrument, BigDecimal gains, BigDecimal losses, BigDecimal netGain) {}
    record Review(long saleId, String instrument, String broker, LocalDate date, String reason) {}
    record Report(int year, BigDecimal shortTermGain, BigDecimal longTermGain, BigDecimal intradayGain, BigDecimal grossDividends,
                  int saleCount, int dividendCount, List<SaleLot> lots, List<Review> reviews, String estimateUnavailable,
                  Map<Term, List<GainContribution>> contributions) {}
    record Estimate(BigDecimal taxableShortTermGain, BigDecimal taxableLongTermGain, BigDecimal longTermExemption,
                    BigDecimal grossDividends, BigDecimal shortTermTax, BigDecimal longTermTax, BigDecimal dividendTax,
                    BigDecimal cess, BigDecimal taxBeforeWithholding, BigDecimal taxWithheld, BigDecimal taxAfterWithholding) {}

    private record Book(long instrumentId, String broker) {}
    private record Purchase(TaxTrade trade, BigDecimal remaining) {}
    private record Rates(int shortTerm, int longTermTenths, long longTermExemption) {}

    private static final MathContext MC = MathContext.DECIMAL128;
    private static final LocalDate RATES_CHANGE = LocalDate.of(2024, 7, 23);
    private static final LocalDate GRANDFATHERING_CUTOFF = LocalDate.of(2018, 2, 1);
    private final PortfolioService portfolio;
    private final InstrumentService instruments;

    PortfolioTaxService(PortfolioService portfolio, InstrumentService instruments) {
        this.portfolio = portfolio;
        this.instruments = instruments;
    }

    @Transactional(readOnly = true)
    public Report report(long user, int year) {
        int currentYear = financialYear(LocalDate.now(ZoneOffset.UTC));
        if (year < 1900 || year > currentYear) throw Api.invalid("Enter a financial year from 1900 through " + currentYear + ".");
        var start = LocalDate.of(year, 4, 1);
        var trades = portfolio.taxTrades(user, start, start.plusYears(1));
        var intradayPurchases = PortfolioService.intradayPurchases(trades);
        var catalogue = instruments.byIds(trades.stream().filter(row -> row.type() == PortfolioMath.Side.SELL)
                .map(TaxTrade::instrumentId).distinct().toList());
        var books = new HashMap<Book, Deque<Purchase>>();
        var incomplete = new HashSet<Book>();
        var lots = new ArrayList<SaleLot>();
        var reviews = new ArrayList<Review>();
        var dividends = BigDecimal.ZERO;
        int sales = 0;
        int dividendCount = 0;
        for (var trade : trades) {
            if (trade.type() == PortfolioMath.Side.DIVIDEND) {
                dividends = dividends.add(trade.units().multiply(trade.price()));
                dividendCount++;
                continue;
            }
            if (intradayPurchases.containsKey(trade.intradaySaleId())) {
                if (trade.type() == PortfolioMath.Side.SELL && !trade.date().isBefore(start)) {
                    sales++;
                    lots.add(lot(trade, intradayPurchases.get(trade.id()), catalogue.get(trade.instrumentId()),
                            trade.units(), Term.INTRADAY));
                }
                continue;
            }
            var book = new Book(trade.instrumentId(), trade.broker());
            var inventory = books.computeIfAbsent(book, ignored -> new ArrayDeque<>());
            if (trade.type() != PortfolioMath.Side.SELL) {
                inventory.addLast(new Purchase(trade, trade.units()));
                continue;
            }

            var instrument = catalogue.get(trade.instrumentId());
            var sold = match(trade, inventory, instrument);
            var matchedUnits = sold.stream().map(SaleLot::units).reduce(BigDecimal.ZERO, BigDecimal::add);
            boolean hasPriorGap = incomplete.contains(book);
            boolean missingUnits = matchedUnits.compareTo(trade.units()) < 0;
            if (missingUnits) incomplete.add(book);
            if (trade.date().isBefore(start)) continue;

            sales++;
            String reason = reviewReason(sold, instrument, trade, missingUnits, hasPriorGap);
            if (reason != null) reviews.add(new Review(trade.id(), instrument.name(), trade.broker(), trade.date(), reason));
            if (!missingUnits && !hasPriorGap) lots.addAll(sold);
        }

        var shortTerm = total(lots, Term.SHORT_TERM);
        var longTerm = total(lots, Term.LONG_TERM);
        String unavailable = null;
        if (rates(year) == null) unavailable = "Tax rates are available for FY 2023–24 through FY 2026–27. The trade report is available for the year you selected.";
        else if (!reviews.isEmpty()) unavailable = "Resolve the sales marked for review before estimating portfolio tax.";
        else if (year == 2024 && lots.stream().filter(PortfolioTaxService::capitalGain).anyMatch(row -> row.sold().isBefore(RATES_CHANGE))
                && lots.stream().filter(PortfolioTaxService::capitalGain).anyMatch(row -> !row.sold().isBefore(RATES_CHANGE))) {
            unavailable = "This year includes sales in both rate periods around 23 July 2024. Use the broker Tax P&L for the split-year estimate.";
        }
        return new Report(year, Money.round(shortTerm), Money.round(longTerm), Money.round(total(lots, Term.INTRADAY)),
                Money.round(dividends), sales, dividendCount,
                List.copyOf(lots), List.copyOf(reviews), unavailable,
                Map.of(Term.SHORT_TERM, contributions(lots, Term.SHORT_TERM), Term.LONG_TERM, contributions(lots, Term.LONG_TERM)));
    }

    private static List<SaleLot> match(TaxTrade sale, Deque<Purchase> inventory, InstrumentService.Instrument instrument) {
        var remaining = sale.units();
        var matched = new ArrayList<SaleLot>();
        while (remaining.signum() > 0 && !inventory.isEmpty()) {
            var purchase = inventory.removeFirst();
            var buy = purchase.trade();
            var units = purchase.remaining().min(remaining);
            boolean longTerm = sale.date().isAfter(buy.date().plusYears(1));
            boolean needsReview = instrument.assetClass() != InstrumentService.AssetClass.EQUITY
                    || buy.date().equals(sale.date()) || (longTerm && buy.date().isBefore(GRANDFATHERING_CUTOFF));
            var term = needsReview ? Term.REVIEW : longTerm ? Term.LONG_TERM : Term.SHORT_TERM;
            matched.add(lot(sale, buy, instrument, units, term));
            remaining = remaining.subtract(units);
            if (purchase.remaining().compareTo(units) > 0) inventory.addFirst(new Purchase(buy, purchase.remaining().subtract(units)));
        }
        return matched;
    }

    private static SaleLot lot(TaxTrade sale, TaxTrade buy, InstrumentService.Instrument instrument, BigDecimal units, Term term) {
        var feeShare = sale.fees().multiply(units).divide(sale.units(), MC);
        var cost = units.multiply(buy.price()).add(buy.fees().multiply(units).divide(buy.units(), MC));
        var proceeds = units.multiply(sale.price()).subtract(feeShare);
        return new SaleLot(sale.id(), buy.id(), instrument.id(), instrument.name(), sale.broker(), buy.date(), sale.date(), units,
                Money.round(proceeds), Money.round(cost), Money.round(proceeds.subtract(cost)), term);
    }

    private static boolean capitalGain(SaleLot lot) {
        return lot.term() == Term.LONG_TERM || lot.term() == Term.SHORT_TERM;
    }

    private static String reviewReason(List<SaleLot> lots, InstrumentService.Instrument instrument, TaxTrade sale,
                                       boolean missingUnits, boolean priorGap) {
        if (missingUnits || priorGap) return "Purchase history is incomplete for this broker and instrument.";
        if (instrument.assetClass() != InstrumentService.AssetClass.EQUITY) return "This asset needs a separate tax treatment.";
        if (lots.stream().anyMatch(row -> row.bought().equals(sale.date()))) return "Check whether the same-day sale was an intraday trade.";
        if (lots.stream().anyMatch(row -> row.term() == Term.REVIEW)) return "A pre-February 2018 purchase needs its verified tax cost basis.";
        return null;
    }

    private static BigDecimal total(List<SaleLot> lots, Term term) {
        return lots.stream().filter(row -> row.term() == term).map(SaleLot::gain).reduce(Money.ZERO, BigDecimal::add);
    }

    private static List<GainContribution> contributions(List<SaleLot> lots, Term term) {
        var byInstrument = lots.stream().filter(row -> row.term() == term)
                .collect(Collectors.groupingBy(SaleLot::instrumentId));
        return byInstrument.values().stream().map(PortfolioTaxService::contribution)
                .sorted(Comparator.<GainContribution, BigDecimal>comparing(row -> row.netGain().abs()).reversed()
                        .thenComparing(GainContribution::instrument).thenComparingLong(GainContribution::instrumentId))
                .toList();
    }

    private static GainContribution contribution(List<SaleLot> lots) {
        var gains = Money.ZERO;
        var losses = Money.ZERO;
        for (var lot : lots) {
            gains = gains.add(lot.gain().max(Money.ZERO));
            losses = losses.add(lot.gain().min(Money.ZERO));
        }
        var first = lots.getFirst();
        return new GainContribution(first.instrumentId(), first.instrument(), gains, losses, gains.add(losses));
    }

    @Transactional(readOnly = true)
    public Estimate estimate(long user, EstimateInput input) {
        if (!input.confirmed()) throw Api.invalid("Confirm the trade history and fee basis before estimating tax.");
        var report = report(user, input.year());
        if (report.estimateUnavailable() != null) throw Api.invalid(report.estimateUnavailable());
        var income = nonnegative(input.otherTaxableIncome());
        var dividends = report.grossDividends().add(nonnegative(input.additionalDividends()));
        var withheld = nonnegative(input.taxWithheld());
        var rates = report.year() == 2024 && report.lots().stream().filter(PortfolioTaxService::capitalGain)
                .anyMatch(row -> row.sold().isBefore(RATES_CHANGE))
                ? new Rates(15, 100, 125_000) : rates(report.year());
        var shortTerm = report.shortTermGain().max(Money.ZERO);
        var longTerm = report.longTermGain().add(report.shortTermGain().min(Money.ZERO)).max(Money.ZERO);
        var exemption = Money.round(longTerm.min(BigDecimal.valueOf(rates.longTermExemption())));
        var taxableLongTerm = longTerm.subtract(exemption);
        var shortTax = percent(shortTerm, rates.shortTerm());
        var longTax = Money.round(taxableLongTerm.multiply(BigDecimal.valueOf(rates.longTermTenths(), 3)));
        var dividendTax = slabTax(income.add(dividends), input.regime(), input.year()).subtract(slabTax(income, input.regime(), input.year()));
        var base = shortTax.add(longTax).add(dividendTax);
        var cess = percent(base, 4);
        var beforeWithholding = base.add(cess);
        return new Estimate(shortTerm, taxableLongTerm, exemption, dividends, shortTax, longTax, dividendTax, cess,
                beforeWithholding, withheld, beforeWithholding.subtract(withheld));
    }

    private static BigDecimal nonnegative(BigDecimal amount) {
        if (amount == null) return Money.ZERO;
        var value = Money.signed(amount);
        if (value.signum() < 0) throw Api.invalid("Enter nonnegative amounts for income, dividends and TDS.");
        return value;
    }

    private static Rates rates(int year) {
        return switch (year) {
            case 2023 -> new Rates(15, 100, 100_000);
            case 2024, 2025, 2026 -> new Rates(20, 125, 125_000);
            default -> null;
        };
    }

    private static BigDecimal slabTax(BigDecimal income, Regime regime, int year) {
        if (regime == Regime.NEW) {
            return switch (year) {
                case 2023 -> brackets(income, new int[]{300_000, 600_000, 900_000, 1_200_000, 1_500_000}, new int[]{0, 5, 10, 15, 20, 30});
                case 2024 -> brackets(income, new int[]{300_000, 700_000, 1_000_000, 1_200_000, 1_500_000}, new int[]{0, 5, 10, 15, 20, 30});
                default -> brackets(income, new int[]{400_000, 800_000, 1_200_000, 1_600_000, 2_000_000, 2_400_000}, new int[]{0, 5, 10, 15, 20, 25, 30});
            };
        }
        int exempt = switch (regime) {
            case OLD_60_TO_79 -> 300_000;
            case OLD_80_OR_OVER -> 500_000;
            default -> 250_000;
        };
        return brackets(income, new int[]{exempt, 500_000, 1_000_000}, new int[]{0, 5, 20, 30});
    }

    private static BigDecimal brackets(BigDecimal income, int[] upperBounds, int[] rates) {
        var total = Money.ZERO;
        var lower = BigDecimal.ZERO;
        for (int i = 0; i < upperBounds.length; i++) {
            var upper = BigDecimal.valueOf(upperBounds[i]);
            total = total.add(percent(income.min(upper).subtract(lower).max(BigDecimal.ZERO), rates[i]));
            lower = upper;
        }
        return total.add(percent(income.subtract(lower).max(BigDecimal.ZERO), rates[rates.length - 1]));
    }

    private static BigDecimal percent(BigDecimal value, int rate) {
        return Money.round(value.multiply(BigDecimal.valueOf(rate, 2)));
    }

    static int financialYear(LocalDate date) {
        return date.getMonthValue() >= 4 ? date.getYear() : date.getYear() - 1;
    }
}
