package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Money;
import com.kadambini.finance_tracker.portfolio.InstrumentService.Exchange;
import com.kadambini.finance_tracker.portfolio.InstrumentService.HeldStock;
import com.kadambini.finance_tracker.portfolio.PriceProvider.Quote;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Component
class DalalOsQuotes {
    private static final Logger LOG = LoggerFactory.getLogger(DalalOsQuotes.class);
    private static final String API = "https://mcp.dalalos.in/v1";
    private static final int BATCH_SIZE = 20;
    private static final BigDecimal PRICE_LIMIT = new BigDecimal("1000000000000000");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final JsonMapper json;
    private final String key;

    static class RateLimited extends IOException {}

    DalalOsQuotes(JsonMapper json, @Value("${app.stock-prices.dalalos-key}") String key) {
        this.json = json;
        this.key = key.strip();
    }

    boolean configured() {
        return !key.isBlank();
    }

    List<Quote> fetch(List<HeldStock> stocks, LocalDate asOf) throws IOException, InterruptedException {
        var byQuery = new HashMap<String, List<HeldStock>>();
        for (var stock : stocks) {
            if (stock.isin() != null || stock.exchange() == Exchange.NSE || stock.code().matches("[0-9]{6}")) {
                var query = stock.isin() != null ? stock.isin() : stock.code();
                byQuery.computeIfAbsent(query, ignored -> new ArrayList<>()).add(stock);
            }
        }
        var queries = byQuery.keySet().stream().sorted().toList();
        var result = new ArrayList<Quote>();
        for (int start = 0; start < queries.size(); start += BATCH_SIZE) {
            var batch = queries.subList(start, Math.min(queries.size(), start + BATCH_SIZE));
            var body = request("/quotes?symbols=" + URLEncoder.encode(String.join(",", batch), StandardCharsets.UTF_8));
            result.addAll(readBatch(body.path("data"), byQuery, asOf));
        }
        var received = result.stream().map(Quote::instrumentId).collect(Collectors.toSet());
        for (var stock : stocks) {
            if (!usesSecurityHistory(stock) || received.contains(stock.id())) continue;
            try {
                historicalClose(stock, asOf.minusDays(7), asOf).ifPresent(result::add);
            } catch (RateLimited exception) {
                LOG.warn("DalalOS rate-limited the ETF closing price lookup");
                break;
            } catch (IOException exception) {
                LOG.warn("Could not retrieve an ETF closing price: {}", exception.getMessage());
            }
        }
        return result;
    }

    Optional<Quote> historicalClose(HeldStock stock, LocalDate from, LocalDate to) throws IOException, InterruptedException {
        if (usesSecurityHistory(stock)) {
            var isin = URLEncoder.encode(stock.isin(), StandardCharsets.UTF_8);
            return readSecurityHistory(request("/security-history/" + isin + "?from=" + from + "&to=" + to), stock, from, to);
        }
        if (stock.isin() == null && stock.exchange() == Exchange.BSE && !stock.code().matches("[0-9]{6}")) {
            return Optional.empty();
        }
        var query = URLEncoder.encode(stock.isin() == null ? stock.code() : stock.isin(), StandardCharsets.UTF_8);
        var body = request("/stocks/" + query + "/price-history?from=" + from + "&to=" + to + "&interval=daily&adjusted=false");
        var series = body.path("data");
        var matchesInstrument = stock.isin() != null ? stock.isin().equals(series.path("isin").asText())
                : stock.exchange() == Exchange.NSE ? stock.code().equals(series.path("nse_symbol").asText())
                : stock.code().equals(series.path("bse_code").asText());
        if (!matchesInstrument || !series.path("currency").asText().equals("INR")
                || !series.path("adjusted").isBoolean() || series.path("adjusted").asBoolean()) return Optional.empty();

        return latestClose(series.path("bars"), "date", stock.id(), from, to, false);
    }

    private static boolean usesSecurityHistory(HeldStock stock) {
        return stock.exchange() == Exchange.NSE && stock.isin() != null && stock.isin().startsWith("INF");
    }

    static Optional<Quote> readSecurityHistory(JsonNode body, HeldStock stock, LocalDate from, LocalDate to) {
        var series = body.path("data");
        if (!usesSecurityHistory(stock) || !body.path("source").asText().equals("nse")
                || !stock.isin().equals(series.path("isin").asText())
                || !series.path("adjusted").isBoolean() || series.path("adjusted").asBoolean()) return Optional.empty();
        return latestClose(series.path("results"), "trade_date", stock.id(), from, to, true);
    }

    private static Optional<Quote> latestClose(JsonNode bars, String dateField, long id, LocalDate from, LocalDate to,
                                               boolean requireEquitySeries) {
        Quote latest = null;
        for (var bar : bars) {
            if (requireEquitySeries && !bar.path("series").asText().equals("EQ")) continue;
            LocalDate date;
            try {
                date = LocalDate.parse(bar.path(dateField).asText());
            } catch (DateTimeParseException invalidDate) {
                continue;
            }
            var close = validPrice(bar.path("close"));
            if (close != null && !date.isBefore(from) && !date.isAfter(to) && (latest == null || date.isAfter(latest.date()))) {
                latest = new Quote(id, date, close);
            }
        }
        return Optional.ofNullable(latest);
    }

    private JsonNode request(String path) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(API + path)).header("Authorization", "Bearer " + key)
                .header("Accept", "application/json").timeout(Duration.ofSeconds(12)).GET().build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 429) throw new RateLimited();
        if (response.statusCode() == 404 && (path.startsWith("/stocks/") || path.startsWith("/security-history/"))) {
            return json.createObjectNode();
        }
        if (response.statusCode() != 200) throw new IOException("DalalOS returned HTTP " + response.statusCode());
        JsonNode body;
        try {
            body = json.readTree(response.body());
        } catch (JacksonException invalidJson) {
            throw new IOException("DalalOS returned invalid quote data", invalidJson);
        }
        if (!body.path("status").asText().equals("success")) throw new IOException("DalalOS quote request failed");
        return body;
    }

    static List<Quote> readBatch(JsonNode rows, Map<String, List<HeldStock>> stocks, LocalDate asOf) {
        var quotes = new HashMap<Long, Quote>();
        for (var row : rows) {
            var quote = row.path("quote");
            if (!row.path("status").asText().equals("success") || !quote.path("currency").asText().equals("INR")) continue;
            var price = validPrice(quote.path("price"));
            if (price == null) continue;
            LocalDate date;
            try {
                date = LocalDate.parse(row.path("as_of").asText());
            } catch (DateTimeParseException invalidDate) {
                continue;
            }
            if (date.isAfter(asOf)) continue;
            for (var stock : stocks.getOrDefault(row.path("query").asText(), List.of())) {
                if (matches(stock, quote, row.path("source").asText())) {
                    var candidate = new Quote(stock.id(), date, price);
                    quotes.merge(stock.id(), candidate, (first, next) -> next.date().isAfter(first.date()) ? next : first);
                }
            }
        }
        return List.copyOf(quotes.values());
    }

    private static BigDecimal validPrice(JsonNode node) {
        if (!node.isNumber()) return null;
        var amount = node.decimalValue();
        if (amount.signum() <= 0 || amount.compareTo(PRICE_LIMIT) >= 0) return null;
        var rounded = Money.round(amount);
        return rounded.signum() > 0 && rounded.compareTo(PRICE_LIMIT) < 0 ? rounded : null;
    }

    private static boolean matches(HeldStock stock, JsonNode quote, String source) {
        if (stock.isin() != null) return stock.isin().equals(quote.path("isin").asText());
        if (stock.exchange() == Exchange.NSE) {
            return source.equals("nse-bhavcopy") && stock.code().equals(quote.path("nse_symbol").asText());
        }
        return source.equals("bse-bhavcopy") && stock.code().equals(quote.path("bse_code").asText());
    }
}
