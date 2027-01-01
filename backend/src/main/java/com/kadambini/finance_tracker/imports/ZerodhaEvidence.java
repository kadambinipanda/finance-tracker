package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.common.Api;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.ooxml.POIXMLException;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.WorkbookFactory;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class ZerodhaEvidence {
    public enum Kind { HOLDINGS, TAX_PNL }
    public record Holding(String symbol, String isin, BigDecimal units, BigDecimal averageCost, boolean restricted) {}
    public record Intraday(String symbol, String isin, LocalDate bought, LocalDate sold, BigDecimal units,
                           BigDecimal buyValue, BigDecimal sellValue) {}
    public record Report(Kind kind, LocalDate asOf, List<Holding> holdings, List<Intraday> intraday) {}

    private static final Pattern HOLDINGS_DATE = Pattern.compile("(?i)^equity holdings statement as on (\\d{4}-\\d{2}-\\d{2})$");
    private static final List<String> HOLDINGS_COLUMNS = List.of("symbol", "isin", "quantity available", "average price",
            "quantity discrepant", "quantity pledged margin", "quantity pledged loan");
    private static final List<String> INTRADAY_COLUMNS = List.of("symbol", "isin", "entry date", "exit date",
            "quantity", "buy value", "sell value");

    private ZerodhaEvidence() {}

    public static Report read(InputStream input, String password) throws IOException {
        try (var workbook = WorkbookFactory.create(new BufferedInputStream(input), password)) {
            var reports = new ArrayList<Report>();
            int rows = 0;
            for (int index = 0; index < workbook.getNumberOfSheets(); index++) {
                if (workbook.isSheetHidden(index) || workbook.isSheetVeryHidden(index)) continue;
                var sheet = workbook.getSheetAt(index);
                rows += sheet.getPhysicalNumberOfRows();
                if (rows > 20_000 || workbook.getNumberOfSheets() > 30) throw Api.invalid("Use a smaller Zerodha report.");
                var report = readSheet(sheet);
                if (report != null) reports.add(report);
            }
            if (reports.size() != 1) throw Api.invalid("Choose one original Zerodha Equity Holdings or Tax P&L workbook.");
            return reports.getFirst();
        } catch (EncryptedDocumentException exception) {
            throw Api.invalid("Enter the workbook password. If you entered one, check that it is correct.");
        } catch (IllegalArgumentException | IllegalStateException | DateTimeParseException | POIXMLException exception) {
            throw Api.invalid("The Zerodha report could not be read. Use the original XLS or XLSX export.");
        }
    }

    private static Report readSheet(Sheet sheet) {
        for (var row : sheet) {
            for (var cell : row) {
                var text = TradebookSpreadsheet.value(cell);
                var asOf = HOLDINGS_DATE.matcher(text);
                if (asOf.matches()) return holdings(sheet, row.getRowNum(), LocalDate.parse(asOf.group(1)));
                if (key(text).equals("equity intraday")) {
                    var header = findHeader(sheet, row.getRowNum(), INTRADAY_COLUMNS);
                    if (header != null) return intraday(sheet, header);
                }
            }
        }
        return null;
    }

    private record Header(int row, Map<String, Integer> columns) {
        String value(Row row, String key) {
            return TradebookSpreadsheet.value(row.getCell(columns.get(key)));
        }
    }

    private static Header findHeader(Sheet sheet, int after, List<String> required) {
        for (int index = after + 1; index <= Math.min(sheet.getLastRowNum(), after + 25); index++) {
            var row = sheet.getRow(index);
            if (row == null) continue;
            var columns = new HashMap<String, Integer>();
            for (var cell : row) columns.put(key(TradebookSpreadsheet.value(cell)), cell.getColumnIndex());
            if (columns.keySet().containsAll(required)) return new Header(index, columns);
            // A different trade table is the end of this section.
            if (columns.containsKey("symbol") && columns.containsKey("quantity")) return null;
        }
        return null;
    }

    private static Report holdings(Sheet sheet, int title, LocalDate asOf) {
        var header = findHeader(sheet, title, HOLDINGS_COLUMNS);
        if (header == null) throw Api.invalid("The workbook has no Equity holdings table.");
        var rows = new ArrayList<Holding>();
        for (int index = header.row() + 1; index <= sheet.getLastRowNum(); index++) {
            var row = sheet.getRow(index);
            if (row == null || header.value(row, "symbol").isBlank()) break;
            var isin = isin(header.value(row, "isin"));
            var units = decimal(header.value(row, "quantity available"));
            var restricted = List.of("quantity discrepant", "quantity pledged margin", "quantity pledged loan").stream()
                    .map(field -> decimal(header.value(row, field))).anyMatch(value -> value.signum() != 0);
            rows.add(new Holding(symbol(header.value(row, "symbol")), isin, units,
                    decimal(header.value(row, "average price")), restricted));
        }
        return new Report(Kind.HOLDINGS, asOf, List.copyOf(rows), List.of());
    }

    private static Report intraday(Sheet sheet, Header header) {
        var rows = new ArrayList<Intraday>();
        for (int index = header.row() + 1; index <= sheet.getLastRowNum(); index++) {
            var row = sheet.getRow(index);
            if (row == null || header.value(row, "symbol").isBlank()) break;
            rows.add(new Intraday(symbol(header.value(row, "symbol")), isin(header.value(row, "isin")),
                    date(header.value(row, "entry date")), date(header.value(row, "exit date")),
                    decimal(header.value(row, "quantity")), decimal(header.value(row, "buy value")),
                    decimal(header.value(row, "sell value"))));
        }
        return new Report(Kind.TAX_PNL, null, List.of(), List.copyOf(rows));
    }

    private static LocalDate date(String value) {
        return LocalDate.parse(value.length() > 10 && value.charAt(10) == 'T' ? value.substring(0, 10) : value);
    }

    private static BigDecimal decimal(String value) {
        if (value.isBlank() || value.equals("-")) return BigDecimal.ZERO;
        var number = new BigDecimal(value.replace(",", "")).stripTrailingZeros();
        if (number.signum() < 0 || number.scale() > 10 || number.precision() - number.scale() > 18) {
            throw new IllegalArgumentException("Invalid amount");
        }
        return number;
    }

    private static String key(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip();
    }

    private static String symbol(String text) {
        if (!text.matches("[A-Za-z0-9][A-Za-z0-9&._-]{0,39}")) throw new IllegalArgumentException("Invalid symbol");
        return text.toUpperCase(Locale.ROOT);
    }

    private static String isin(String text) {
        if (!text.matches("IN[A-Z0-9]{10}")) throw new IllegalArgumentException("Invalid ISIN");
        return text;
    }
}
