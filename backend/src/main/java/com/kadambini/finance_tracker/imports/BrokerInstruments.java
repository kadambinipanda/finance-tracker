package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.portfolio.AmfiDirectory;
import com.kadambini.finance_tracker.portfolio.InstrumentService;
import com.kadambini.finance_tracker.portfolio.InstrumentService.AssetClass;
import com.kadambini.finance_tracker.portfolio.InstrumentService.Exchange;
import com.kadambini.finance_tracker.portfolio.InstrumentService.Instrument;
import com.kadambini.finance_tracker.portfolio.InstrumentService.Key;
import com.kadambini.finance_tracker.portfolio.InstrumentService.Type;
import org.apache.commons.csv.CSVRecord;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

final class BrokerInstruments {
    record Reference(String symbol, String schemeCode, String isin, String name, String exchange, String segment) {
        boolean fundMarked() {
            return !schemeCode.isEmpty() || segment.equals("MF") || segment.startsWith("MUTUAL FUND")
                    || exchange.equals("MF") || exchange.equals("BSE STAR MF") || exchange.equals("BSESTAR")
                    || symbol.matches("INF[A-Z0-9]{9}") || (isin.startsWith("INF") && !stockVenue())
                    || (isin.startsWith("INF") && !isTicker(symbol));
        }

        boolean stockVenue() {
            return exchange.equals("NSE") || exchange.equals("BSE");
        }

        boolean mightBeFund() {
            return fundMarked() || (exchange.isEmpty() && !isTicker(symbol) && (!name.isEmpty() || !symbol.isEmpty()));
        }

        String stockIsin() {
            return stockVenue() && !mightBeFund() && !UNSUPPORTED.contains(segment) && isTicker(symbol)
                    && isin.matches("IN[A-Z0-9]{10}") ? isin : null;
        }
    }

    record Resolved(long id, String code, InstrumentService.Input proposed) {}

    private static final Set<String> UNSUPPORTED = Set.of("NFO", "BFO", "FNO", "F&O", "FO", "FUTURES", "OPTIONS",
            "DERIVATIVES", "COMMODITY", "CURRENCY", "MCX", "CDS");
    private final Map<String, List<Instrument>> existing;
    private final Map<String, Reference> stockListings;
    private final Map<String, List<Long>> importedPositions;
    private final Map<Key, Long> pending = new HashMap<>();
    private final AmfiDirectory.Snapshot directory;
    private final Exchange defaultExchange;

    BrokerInstruments(long user, InstrumentService instruments, AmfiDirectory amfi, List<Reference> references,
                      Exchange defaultExchange) {
        this.defaultExchange = defaultExchange;
        this.directory = references.stream().anyMatch(Reference::mightBeFund) ? amfi.snapshot() : null;
        var codes = new HashSet<String>();
        for (var reference : references) {
            if (!reference.symbol().isEmpty()) codes.add(reference.symbol());
            if (!reference.schemeCode().isEmpty()) codes.add(reference.schemeCode());
            if (reference.mightBeFund()) findFunds(reference).forEach(fund -> codes.add(fund.code()));
        }
        this.existing = instruments.byCodes(codes);
        this.stockListings = references.stream().filter(ref -> ref.stockIsin() != null)
                .sorted(Comparator.comparing((Reference ref) -> !hasListing(ref))
                        .thenComparing(ref -> !ref.exchange().equals("NSE")).thenComparing(Reference::symbol))
                .collect(Collectors.toMap(Reference::stockIsin, ref -> ref, (first, other) -> first));
        this.importedPositions = instruments.importedStockPositions(user, stockListings.keySet());
    }

    private boolean hasListing(Reference ref) {
        return existing.getOrDefault(ref.symbol(), List.of()).stream().anyMatch(instrument ->
                instrument.type() == Type.STOCK && instrument.exchange().name().equals(ref.exchange()));
    }

    static Reference reference(ImportService.Source source, CSVRecord row, Map<String, String> mapping) {
        var symbol = InstrumentService.code(CsvFiles.value(row, mapping, "code"));
        var schemeCode = CsvFiles.value(row, mapping, "schemeCode");
        if (schemeCode.isEmpty() && CsvFiles.headerKey(mapping.getOrDefault("code", "")).matches("(?:amfi )?scheme code|amfi code|amfi")) {
            schemeCode = symbol;
            symbol = "";
        }
        var isin = InstrumentService.code(CsvFiles.value(row, mapping, "isin"));
        if (isin.isEmpty() && symbol.matches("INF[A-Z0-9]{9}")) isin = symbol;
        var exchange = InstrumentService.code(CsvFiles.value(row, mapping, "exchange"));
        var segment = InstrumentService.code(CsvFiles.value(row, mapping, "segment"));
        // Zerodha's Equity (external trades) export has no execution venue.
        if (source == ImportService.Source.ZERODHA && segment.equals("EQ") && exchange.equals("UNKNOWN")) {
            exchange = "";
        }
        return new Reference(symbol, schemeCode, isin, CsvFiles.value(row, mapping, "name"), exchange, segment);
    }

    Resolved resolve(Reference ref) {
        if (UNSUPPORTED.contains(ref.segment()) || UNSUPPORTED.contains(ref.exchange())) {
            throw new IllegalArgumentException("This trade is outside the stocks and mutual funds importer.");
        }
        if (ref.mightBeFund()) {
            var funds = findFunds(ref);
            if (funds.size() > 1) throw new IllegalArgumentException("Multiple fund plans match. Map the AMFI scheme code or ISIN to select the correct plan.");
            if (funds.size() == 1) {
                var fund = funds.getFirst();
                if (!ref.schemeCode().isEmpty() && !ref.schemeCode().equals(fund.code())) {
                    throw new IllegalArgumentException("The AMFI scheme code and ISIN identify different funds.");
                }
                return useOrStage(new InstrumentService.Input(Type.MF, fund.code(), limitName(fund.name()), null, fund.assetClass()));
            }
            if (ref.schemeCode().matches("[0-9]{1,40}")) {
                String name = displayName(ref, ref.schemeCode());
                return useOrStage(new InstrumentService.Input(Type.MF, ref.schemeCode(), name, null, AssetClass.OTHER));
            }
            if (ref.fundMarked()) throw new IllegalArgumentException("AMFI could not identify this fund. Map its numeric AMFI scheme code or check its ISIN.");
        }

        if (!isTicker(ref.symbol())) throw new IllegalArgumentException("Map a stock trading symbol, or a fund’s AMFI scheme code or ISIN.");
        if (!ref.exchange().isEmpty() && !ref.stockVenue()) throw new IllegalArgumentException("Use NSE or BSE for the stock exchange.");
        var exchange = ref.stockVenue() ? Exchange.valueOf(ref.exchange()) : defaultExchange;
        if (exchange == null) {
            var matches = existing.getOrDefault(ref.symbol(), List.of()).stream()
                    .filter(instrument -> instrument.type() == Type.STOCK).toList();
            if (matches.size() == 1) return found(matches.getFirst());
            throw new IllegalArgumentException("Map the stock exchange column or select a default stock exchange for this file.");
        }
        var isin = ref.stockIsin();
        if (isin != null) {
            var previous = importedPositions.getOrDefault(isin, List.of());
            if (previous.size() > 1) throw new IllegalArgumentException("More than one holding matches this stock ISIN.");
            if (previous.size() == 1) return new Resolved(previous.getFirst(), ref.symbol(), null);
            // Holdings follow the security's ISIN. The original execution exchange stays on each trade.
            ref = stockListings.get(isin);
            exchange = Exchange.valueOf(ref.exchange());
        }
        var assetClass = ref.isin().startsWith("INF") ? AssetClass.OTHER : AssetClass.EQUITY;
        return useOrStage(new InstrumentService.Input(Type.STOCK, ref.symbol(), displayName(ref, ref.symbol()), exchange, assetClass));
    }

    private List<AmfiDirectory.Scheme> findFunds(Reference reference) {
        if (directory == null) return List.of();
        if (reference.isin().startsWith("INF")) {
            var funds = directory.byIdentifier(reference.isin());
            if (!funds.isEmpty() || reference.schemeCode().isEmpty()) return funds;
        }
        if (!reference.schemeCode().isEmpty()) return directory.byIdentifier(reference.schemeCode());
        return directory.byName(reference.name().isEmpty() ? reference.symbol() : reference.name());
    }

    private Resolved useOrStage(InstrumentService.Input proposed) {
        var current = existing.getOrDefault(proposed.code(), List.of()).stream()
                .filter(item -> item.key().equals(proposed.key())).findFirst();
        if (current.isPresent()) return found(current.get());
        long id = pending.computeIfAbsent(proposed.key(), key -> -1L - pending.size());
        return new Resolved(id, proposed.code(), proposed);
    }

    private static Resolved found(Instrument instrument) {
        return new Resolved(instrument.id(), instrument.code(), null);
    }

    private static boolean isTicker(String value) {
        return value.matches("[A-Z0-9][A-Z0-9&._-]{0,39}");
    }

    private static String displayName(Reference reference, String fallback) {
        return limitName(!reference.name().isEmpty() ? reference.name() : !reference.symbol().isEmpty() ? reference.symbol() : fallback);
    }

    private static String limitName(String name) {
        return name.length() > 200 ? name.substring(0, 200) : name;
    }
}
