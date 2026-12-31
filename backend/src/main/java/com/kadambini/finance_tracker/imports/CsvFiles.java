package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.common.Api;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class CsvFiles {
    static final int MAX_ROWS = 5000;
    static final int MAX_CHARS = 2_000_000;
    static final int MAX_COLUMNS = 100;

    private static final List<DateTimeFormatter> DATES = List.of("uuuu-M-d", "d/M/uuuu", "d-M-uuuu", "d.M.uuuu",
            "d/M/uu", "d-M-uu", "d.M.uu", "d-MMM-uuuu", "d-MMM-uu", "d MMM uuuu", "MMM d, uuuu")
            .stream().map(pattern -> new DateTimeFormatterBuilder()
            .parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT)).toList();

    private CsvFiles() {}

    record Document(List<String> headers, List<CSVRecord> records) {}

    static Document read(String csv, boolean headersOnly) {
        if (csv.isBlank() || csv.length() > MAX_CHARS) {
            throw Api.invalid("Select a CSV file under 2 MB.");
        }
        if (csv.startsWith("\uFEFF")) {
            csv = csv.substring(1);
        }
        try (var parser = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true)
                .setIgnoreEmptyLines(true).setTrim(true).get().parse(new StringReader(csv))) {
            var headers = parser.getHeaderNames();
            if (headers.isEmpty() || headers.size() > MAX_COLUMNS || headers.stream().distinct().count() != headers.size()) {
                throw Api.invalid("Provide a CSV header row with distinct column names.");
            }
            var rows = new ArrayList<CSVRecord>();
            if (!headersOnly) {
                for (CSVRecord row : parser) {
                    if (rows.size() == MAX_ROWS) {
                        throw Api.invalid("Split the CSV into files of at most 5,000 rows.");
                    }
                    rows.add(row);
                }
                if (rows.isEmpty()) {
                    throw Api.invalid("The file has no data rows.");
                }
            }
            return new Document(List.copyOf(headers), List.copyOf(rows));
        } catch (IOException | UncheckedIOException | IllegalArgumentException exception) {
            throw Api.invalid("The file is not a readable comma-separated CSV.");
        }
    }

    static Map<String, String> mapping(ImportService.Source source, List<String> headers) {
        var aliases = new LinkedHashMap<String, List<String>>();
        aliases.put("date", List.of("trade date", "transaction date", "execution date", "date", "order execution time",
                "order time", "order date", "value date"));
        if (source == ImportService.Source.GENERIC) {
            aliases.put("amount", List.of("amount", "transaction amount", "net amount", "value"));
            aliases.put("type", List.of("type", "direction", "debit credit", "dr cr", "transaction type"));
            aliases.put("description", List.of("description", "narration", "particulars", "remarks", "memo"));
            aliases.put("merchant", List.of("merchant", "payee"));
            aliases.put("notes", List.of("notes", "comment"));
        } else {
            aliases.put("code", List.of("symbol", "trading symbol", "tradingsymbol", "stock symbol", "scrip code", "ticker"));
            aliases.put("schemeCode", List.of("amfi scheme code", "scheme code", "amfi code"));
            aliases.put("isin", List.of("isin", "isin code", "security isin", "scheme isin"));
            aliases.put("name", List.of("scheme name", "fund name", "mutual fund name", "stock name", "instrument name", "security name"));
            aliases.put("type", List.of("trade type", "buy sell", "transaction type", "order type", "type", "side", "transaction"));
            aliases.put("units", List.of("executed quantity", "filled quantity", "traded quantity", "quantity", "units", "qty"));
            aliases.put("price", List.of("trade price", "executed price", "average price", "avg price", "price", "nav"));
            aliases.put("fees", List.of("fees", "charges", "brokerage"));
            aliases.put("exchange", List.of("exchange", "market"));
            aliases.put("segment", List.of("segment", "instrument type", "asset type"));
            aliases.put("externalId", source == ImportService.Source.ZERODHA
                    ? List.of("trade id", "trade number", "execution id")
                    : List.of("trade id", "execution id", "order id", "order number"));
            aliases.put("status", List.of("order status", "trade status", "status"));
        }
        var normalized = new LinkedHashMap<String, String>();
        headers.forEach(header -> normalized.putIfAbsent(headerKey(header), header));
        var mapping = new LinkedHashMap<String, String>();
        aliases.forEach((field, choices) -> choices.stream().filter(normalized::containsKey).findFirst()
                .ifPresent(alias -> mapping.put(field, normalized.get(alias))));
        return mapping;
    }

    static String headerKey(String header) {
        return header == null ? "" : header.strip().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip();
    }

    static String value(CSVRecord row, Map<String, String> mapping, String field) {
        String column = mapping.get(field);
        return column == null || column.isBlank() ? "" : row.get(column).strip();
    }

    static LocalDate date(String input) {
        String date = input.strip().replaceFirst("(?:[T ]\\d{1,2}:\\d{2}).*$", "");
        for (var format : DATES) {
            try {
                return LocalDate.parse(date, format);
            } catch (DateTimeParseException ignored) {
                // Try the next explicitly supported date pattern.
            }
        }
        throw new IllegalArgumentException("Use a recognized date such as YYYY-MM-DD or DD/MM/YYYY.");
    }

    static BigDecimal number(String input) {
        try {
            var value = input.replace("₹", "").replace(",", "").strip();
            if (value.startsWith("(") && value.endsWith(")")) {
                value = "-" + value.substring(1, value.length() - 1);
            }
            return new BigDecimal(value);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("A mapped number is blank or invalid.");
        }
    }
}
