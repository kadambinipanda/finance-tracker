package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Money;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class AmfiDirectory {
    private static final Logger LOG = LoggerFactory.getLogger(AmfiDirectory.class);
    private static final Duration MAX_AGE = Duration.ofHours(12);
    private static final Duration RETRY_DELAY = Duration.ofMinutes(1);
    private static final java.time.format.DateTimeFormatter NAV_DATE = new DateTimeFormatterBuilder()
            .parseCaseInsensitive().appendPattern("d-MMM-uuuu").toFormatter(Locale.ENGLISH);

    public record Scheme(String code, String name, InstrumentService.AssetClass assetClass) {}
    private record Entry(Scheme scheme, String name, String isin, String reinvestmentIsin, String nav, String date) {}

    public static class Snapshot {
        private final List<Entry> entries;
        private final Map<String, List<Scheme>> byIdentifier = new HashMap<>();
        private final Map<String, List<Scheme>> byName = new HashMap<>();

        private Snapshot(List<Entry> entries) {
            this.entries = List.copyOf(entries);
            for (var entry : entries) {
                var scheme = entry.scheme();
                add(byIdentifier, scheme.code(), scheme);
                if (entry.isin().matches("INF[A-Z0-9]{9}")) add(byIdentifier, entry.isin(), scheme);
                if (entry.reinvestmentIsin().matches("INF[A-Z0-9]{9}")) add(byIdentifier, entry.reinvestmentIsin(), scheme);
                add(byName, nameKey(entry.name()), scheme);
                add(byName, nameKey(scheme.name()), scheme);
            }
        }

        private static void add(Map<String, List<Scheme>> map, String key, Scheme scheme) {
            var schemes = map.computeIfAbsent(key, ignored -> new ArrayList<>());
            if (schemes.stream().noneMatch(existing -> existing.code().equals(scheme.code()))) schemes.add(scheme);
        }

        public List<Scheme> byIdentifier(String key) {
            return List.copyOf(byIdentifier.getOrDefault(key, List.of()));
        }

        public List<Scheme> byName(String name) {
            return List.copyOf(byName.getOrDefault(nameKey(name), List.of()));
        }

        List<PriceProvider.Quote> quotes(Map<String, Long> fundIds) {
            var quotes = new HashMap<Long, PriceProvider.Quote>();
            for (var entry : entries) {
                var id = fundIds.get(entry.scheme().code());
                if (id == null) continue;
                try {
                    var amount = Money.round(new BigDecimal(entry.nav()));
                    if (amount.signum() > 0) {
                        var date = LocalDate.parse(entry.date(), NAV_DATE);
                        var quote = new PriceProvider.Quote(id, date, amount);
                        quotes.merge(id, quote, (old, candidate) -> candidate.date().isBefore(old.date()) ? old : candidate);
                    }
                } catch (NumberFormatException | DateTimeParseException ignored) {
                    // A scheme can be present before its first NAV is published.
                }
            }
            return quotes.values().stream().sorted(java.util.Comparator.comparingLong(PriceProvider.Quote::instrumentId)).toList();
        }

        private static String nameKey(String value) {
            return value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ")
                    .replaceAll("\\b(?:plan|option)\\b", " ").replaceAll("\\s+", " ").strip();
        }
    }

    private final URI url;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private Snapshot current = new Snapshot(List.of());
    private Instant nextRefresh = Instant.EPOCH;
    private Instant nextAttempt = Instant.EPOCH;

    AmfiDirectory(@Value("${app.amfi.url}") URI url) {
        this.url = url;
    }

    public synchronized Snapshot snapshot() {
        return snapshot(false);
    }

    synchronized Snapshot refresh() {
        return snapshot(true);
    }

    private Snapshot snapshot(boolean refresh) {
        var now = Instant.now();
        if (now.isBefore(nextAttempt) || (!refresh && now.isBefore(nextRefresh))) return current;
        try {
            var response = http.send(HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(15)).build(), HttpResponse.BodyHandlers.ofInputStream());
            try (var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
                var loaded = read(reader);
                if (loaded.entries.isEmpty()) throw new IOException("No schemes were found");
                current = loaded;
                nextRefresh = Instant.now().plus(MAX_AGE);
                return current;
            }
        } catch (IOException exception) {
            LOG.warn("AMFI directory refresh failed: {}", exception.getMessage());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } finally {
            nextAttempt = Instant.now().plus(RETRY_DELAY);
        }
        return current;
    }

    static Snapshot read(BufferedReader reader) throws IOException {
        var entries = new ArrayList<Entry>();
        var assetClass = InstrumentService.AssetClass.OTHER;
        String line;
        while ((line = reader.readLine()) != null) {
            var title = line.strip().toLowerCase(Locale.ROOT);
            if (title.startsWith("open ended schemes") || title.startsWith("close ended schemes") || title.startsWith("interval scheme")) {
                assetClass = title.contains("(equity scheme") ? InstrumentService.AssetClass.EQUITY
                        : title.contains("(debt scheme") || title.contains("(income scheme") ? InstrumentService.AssetClass.DEBT
                        : title.contains("(hybrid scheme") ? InstrumentService.AssetClass.HYBRID : InstrumentService.AssetClass.OTHER;
            }
            var fields = line.split(";", -1);
            if ((fields.length != 6 && fields.length != 8) || !fields[0].strip().matches("[0-9]{1,40}") || fields[3].isBlank()) continue;
            String name = fields[3].strip();
            String fullName = fields.length == 8
                    ? String.join(" - ", java.util.stream.Stream.of(name, fields[4].strip(), fields[5].strip()).filter(s -> !s.isBlank() && !s.equals("-")).toList())
                    : name;
            var scheme = new Scheme(fields[0].strip(), fullName, assetClass);
            entries.add(new Entry(scheme, name, fields[1].strip(), fields[2].strip(), fields[fields.length - 2].strip(), fields[fields.length - 1].strip()));
        }
        return new Snapshot(entries);
    }
}
