package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.portfolio.AmfiDirectory;
import com.kadambini.finance_tracker.portfolio.InstrumentService;
import com.kadambini.finance_tracker.portfolio.InstrumentService.AssetClass;
import com.kadambini.finance_tracker.portfolio.InstrumentService.Exchange;
import com.kadambini.finance_tracker.portfolio.InstrumentService.Instrument;
import com.kadambini.finance_tracker.portfolio.InstrumentService.Key;
import com.kadambini.finance_tracker.portfolio.InstrumentService.Type;
import org.apache.commons.csv.CSVRecord;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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
    }

    record Resolved(long id, String code, InstrumentService.Input proposed) {}

    private static final Set<String> UNSUPPORTED = Set.of("NFO", "BFO", "FNO", "F&O", "FO", "FUTURES", "OPTIONS",
            "DERIVATIVES", "COMMODITY", "CURRENCY", "MCX", "CDS");
    private final Map<String, List<Instrument>> existing;
    private final Map<Key, Long> pending = new HashMap<>();
    private final AmfiDirectory.Snapshot directory;
    private final Exchange defaultExchange;

    BrokerInstruments(InstrumentService instruments, AmfiDirectory amfi, List<Reference> references, Exchange defaultExchange) {
        this.defaultExchange = defaultExchange;
        this.directory = references.stream().anyMatch(Reference::mightBeFund) ? amfi.snapshot() : null;
        var codes = new HashSet<String>();
        for (var reference : references) {
            if (!reference.symbol().isEmpty()) codes.add(reference.symbol());
            if (!reference.schemeCode().isEmpty()) codes.add(reference.schemeCode());
            if (reference.mightBeFund()) findFunds(reference).forEach(fund -> codes.add(fund.code()));
        }
        this.existing = instruments.byCodes(codes);
    }

    static Reference reference(CSVRecord row, Map<String, String> mapping) {
        var symbol = InstrumentService.code(CsvFiles.value(row, mapping, "code"));
        var schemeCode = CsvFiles.value(row, mapping, "schemeCode");
        if (schemeCode.isEmpty() && CsvFiles.headerKey(mapping.getOrDefault("code", "")).matches("(?:amfi )?scheme code|amfi code|amfi")) {
            schemeCode = symbol;
            symbol = "";
        }
        var isin = InstrumentService.code(CsvFiles.value(row, mapping, "isin"));
        if (isin.isEmpty() && symbol.matches("INF[A-Z0-9]{9}")) isin = symbol;
        return new Reference(symbol, schemeCode, isin, CsvFiles.value(row, mapping, "name"),
                InstrumentService.code(CsvFiles.value(row, mapping, "exchange")),
                InstrumentService.code(CsvFiles.value(row, mapping, "segment")));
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
            var matches = existing.getOrDefault(ref.symbol(), List.of());
            if (matches.size() == 1) return found(matches.getFirst());
            throw new IllegalArgumentException("Map the stock exchange column or select a default stock exchange for this file.");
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
