package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.common.Api;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.WorkbookFactory;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

final class StatementSpreadsheet {
    private static final int MAX_ROWS = 5000;
    private static final int MAX_COLUMNS = 60;

    record SheetRow(@Positive int number, @NotNull @Size(max = MAX_COLUMNS) List<@NotNull @Size(max = 2000) String> cells) {
        String cell(Integer index) {
            return index == null || index >= cells.size() ? "" : cells.get(index);
        }
    }

    record Sheet(List<String> sheets, int index, int columns, List<SheetRow> rows) {}

    record Mapping(@Positive int header, @NotNull Integer date, @NotNull Integer description, Integer debit,
                   Integer credit, Integer amount, Integer direction, Integer reference,
                   @NotEmpty @Size(max = MAX_ROWS) List<@Valid @NotNull SheetRow> rows) {}

    private StatementSpreadsheet() {}

    static Sheet read(InputStream stream, String password, int sheetIndex) {
        try (var workbook = WorkbookFactory.create(new BufferedInputStream(stream), password)) {
            if (sheetIndex < 0 || sheetIndex >= workbook.getNumberOfSheets()) {
                throw Api.invalid("Choose a worksheet from this Excel file.");
            }
            var sheet = workbook.getSheetAt(sheetIndex);
            var sheetNames = new ArrayList<String>();
            for (int index = 0; index < workbook.getNumberOfSheets(); index++) {
                sheetNames.add(workbook.getSheetName(index));
            }
            var formatter = new DataFormatter(Locale.ENGLISH);
            formatter.setUseCachedValuesForFormulaCells(true);
            var rows = new ArrayList<SheetRow>();
            int columns = 0;
            for (var row : sheet) {
                var cells = new ArrayList<String>();
                int count = Math.max(0, row.getLastCellNum());
                if (count > MAX_COLUMNS) {
                    throw Api.invalid("Use a worksheet with at most 60 columns.");
                }
                for (int index = 0; index < count; index++) {
                    var cell = row.getCell(index);
                    String value = "";
                    if (cell != null) {
                        var type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
                        value = type == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)
                                ? cell.getLocalDateTimeCellValue().toLocalDate().toString() : formatter.formatCellValue(cell).strip();
                    }
                    if (value.length() > 2000) {
                        throw Api.invalid("Use worksheet cells with at most 2,000 characters.");
                    }
                    cells.add(value);
                }
                if (cells.stream().anyMatch(value -> !value.isEmpty())) {
                    if (rows.size() == MAX_ROWS) {
                        throw Api.invalid("Split the statement into worksheets with at most 5,000 rows.");
                    }
                    columns = Math.max(columns, count);
                    rows.add(new SheetRow(row.getRowNum() + 1, cells));
                }
            }
            if (rows.isEmpty()) {
                throw Api.invalid("Choose a worksheet containing transaction data.");
            }
            return new Sheet(sheetNames, sheetIndex, columns, rows);
        } catch (EncryptedDocumentException exception) {
            throw Api.invalid("Enter the password to open this protected Excel file.");
        } catch (IOException | IllegalArgumentException | IllegalStateException exception) {
            throw Api.invalid("The workbook could not be read. Download it as an XLS or XLSX file and try again.");
        }
    }

    static List<StatementPdfReader.Line> map(Mapping input) {
        var indices = java.util.Arrays.asList(input.date(), input.description(), input.debit(),
                input.credit(), input.amount(), input.direction(), input.reference());
        if (indices.stream().filter(Objects::nonNull).anyMatch(index -> index < 0 || index >= MAX_COLUMNS)
                || input.date().equals(input.description())
                || input.amount() == null && (input.debit() == null || input.credit() == null || input.debit().equals(input.credit()))) {
            throw Api.invalid("Map the date, details, and either a signed amount or separate debit and credit columns.");
        }
        var rows = input.rows().stream().filter(row -> row.number() > input.header()).map(row -> mapRow(input, row)).toList();
        if (rows.isEmpty()) {
            throw Api.invalid("Choose a header with transaction rows below it.");
        }
        return rows;
    }

    private static StatementPdfReader.Line mapRow(Mapping input, SheetRow row) {
        var description = row.cell(input.description()).strip();
        String display = description.substring(0, Math.min(255, description.length()));
        var reference = row.cell(input.reference());
        reference = reference.isBlank() ? null : reference.substring(0, Math.min(100, reference.length()));
        try {
            if (description.isBlank()) {
                throw new IllegalArgumentException("Add a transaction description.");
            }
            var date = CsvFiles.date(row.cell(input.date()));
            var amount = input.amount() == null ? debitCredit(row.cell(input.debit()), row.cell(input.credit()))
                    : signed(row.cell(input.amount()), row.cell(input.direction()));
            return new StatementPdfReader.Line(row.number(), 0, date, display, amount, reference, null);
        } catch (IllegalArgumentException exception) {
            return new StatementPdfReader.Line(row.number(), 0, null, display, null, reference, exception.getMessage());
        }
    }

    private static BigDecimal debitCredit(String debit, String credit) {
        BigDecimal withdrawn = unsigned(debit);
        BigDecimal deposited = unsigned(credit);
        if ((withdrawn.signum() == 0) == (deposited.signum() == 0)) {
            throw new IllegalArgumentException("Enter either a debit or a credit amount.");
        }
        return deposited.subtract(withdrawn);
    }

    private static BigDecimal unsigned(String value) {
        return value.isBlank() || value.matches("[-–—]") ? BigDecimal.ZERO : signed(value, "").abs();
    }

    private static BigDecimal signed(String amount, String direction) {
        var raw = amount.strip().toUpperCase(Locale.ROOT);
        var type = direction.strip().toUpperCase(Locale.ROOT);
        if (type.isEmpty() && raw.matches(".*(?:CR|DR)$")) {
            type = raw.substring(raw.length() - 2);
        }
        var value = CsvFiles.number(raw.replaceFirst("^(?:INR|RS\\.?)\\s*", "")
                .replaceFirst("\\s*(?:CR|DR)$", "").strip());
        if (value.signum() == 0) {
            throw new IllegalArgumentException("Enter a nonzero transaction amount.");
        }
        return switch (type) {
            case "", "AMOUNT" -> value;
            case "C", "CR", "CREDIT", "INCOME", "DEPOSIT" -> value.abs();
            case "D", "DR", "DEBIT", "EXPENSE", "WITHDRAWAL" -> value.abs().negate();
            default -> throw new IllegalArgumentException("Use debit or credit in the direction column.");
        };
    }
}
