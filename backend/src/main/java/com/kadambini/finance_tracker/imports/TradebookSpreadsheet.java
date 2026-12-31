package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.common.Api;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.ooxml.POIXMLException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.NumberToTextConverter;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

final class TradebookSpreadsheet {
    record Worksheet(int index, String name) {}
    record Result(List<Worksheet> sheets, Integer sheet, String csv, List<Integer> rowNumbers) {}
    private record Header(int rowIndex, LinkedHashMap<Integer, String> columns) {}

    private static final List<String> REQUIRED = List.of("date", "type", "units", "price");
    private static final List<String> INSTRUMENT_FIELDS = List.of("code", "schemeCode", "isin", "name");

    private TradebookSpreadsheet() {}

    static Result read(InputStream stream, String password, ImportService.Source source, Integer target) throws IOException {
        if (source != ImportService.Source.ZERODHA && source != ImportService.Source.GROWW) {
            throw Api.invalid("Choose Zerodha or Groww to import an Excel tradebook.");
        }
        try (var workbook = WorkbookFactory.create(new BufferedInputStream(stream), password)) {
            var headers = new LinkedHashMap<Worksheet, Header>();
            for (int index = 0; index < workbook.getNumberOfSheets(); index++) {
                if (workbook.isSheetHidden(index) || workbook.isSheetVeryHidden(index)) continue;
                var sheet = workbook.getSheetAt(index);
                findHeader(sheet, source).ifPresent(header -> headers.put(
                        new Worksheet(workbook.getSheetIndex(sheet), sheet.getSheetName()), header));
            }
            var sheets = List.copyOf(headers.keySet());
            if (sheets.isEmpty()) throw Api.invalid("No trade table found. Use a Zerodha or Groww report with trade dates, sides, quantities and prices.");
            if (target == null && sheets.size() > 1) return new Result(sheets, null, null, List.of());
            var selected = target == null ? sheets.getFirst() : sheets.stream().filter(sheet -> sheet.index() == target)
                    .findFirst().orElseThrow(() -> Api.invalid("Choose a worksheet containing a trade table."));
            return toCsv(workbook.getSheetAt(selected.index()), headers.get(selected), sheets, selected.index());
        } catch (EncryptedDocumentException exception) {
            throw Api.invalid("Enter the workbook password. If you entered one, check that it is correct.");
        } catch (IllegalArgumentException | IllegalStateException | POIXMLException exception) {
            throw Api.invalid("The tradebook could not be read. Choose a valid XLS or XLSX file.");
        }
    }

    private static Optional<Header> findHeader(Sheet sheet, ImportService.Source source) {
        for (var row : sheet) {
            var columns = new LinkedHashMap<Integer, String>();
            for (var cell : row) {
                if (cellType(cell) != CellType.STRING) continue;
                var label = cell.getStringCellValue().strip();
                if (!label.isEmpty()) columns.put(cell.getColumnIndex(), label);
            }
            if (columns.size() < REQUIRED.size() + 1) continue;
            var mapping = CsvFiles.mapping(source, List.copyOf(columns.values()));
            if (mapping.keySet().containsAll(REQUIRED) && INSTRUMENT_FIELDS.stream().anyMatch(mapping::containsKey)) {
                return Optional.of(new Header(row.getRowNum(), columns));
            }
        }
        return Optional.empty();
    }

    private static Result toCsv(Sheet sheet, Header header, List<Worksheet> sheets, int index) throws IOException {
        if (header.columns().size() > CsvFiles.MAX_COLUMNS) throw Api.invalid("Use a trade worksheet with at most 100 columns.");
        var originalLabels = List.copyOf(header.columns().values());
        var labels = new ArrayList<String>();
        for (var label : originalLabels) {
            var unique = label;
            for (int duplicate = 2; labels.contains(unique); duplicate++) unique = label + " (" + duplicate + ")";
            labels.add(unique);
        }
        var buffer = new StringWriter();
        var rowNumbers = new ArrayList<Integer>();
        try (var csv = new CSVPrinter(buffer, CSVFormat.DEFAULT)) {
            csv.printRecord(labels);
            for (var row : sheet) {
                if (row.getRowNum() <= header.rowIndex()) continue;
                var values = header.columns().keySet().stream().map(column -> value(row.getCell(column))).toList();
                if (values.stream().allMatch(String::isBlank) || values.equals(originalLabels)) continue;
                if (rowNumbers.size() == CsvFiles.MAX_ROWS) throw Api.invalid("Split the tradebook into worksheets of at most 5,000 trades.");
                csv.printRecord(values);
                if (buffer.getBuffer().length() > CsvFiles.MAX_CHARS) throw Api.invalid("Split this trade worksheet into smaller files.");
                rowNumbers.add(row.getRowNum() + 1);
            }
        }
        if (rowNumbers.isEmpty()) throw Api.invalid("There are no trades below the header in this worksheet.");
        return new Result(sheets, index, buffer.toString(), List.copyOf(rowNumbers));
    }

    private static String value(Cell cell) {
        if (cell == null) return "";
        return switch (cellType(cell)) {
            case STRING -> cell.getStringCellValue().strip();
            case NUMERIC -> DateUtil.isCellDateFormatted(cell) ? cell.getLocalDateTimeCellValue().toString()
                    : new BigDecimal(NumberToTextConverter.toText(cell.getNumericCellValue())).toPlainString();
            case BOOLEAN -> Boolean.toString(cell.getBooleanCellValue());
            case ERROR -> "#ERROR";
            default -> "";
        };
    }

    private static CellType cellType(Cell cell) {
        return cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
    }
}
