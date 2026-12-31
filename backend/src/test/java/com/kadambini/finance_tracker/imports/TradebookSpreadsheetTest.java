package com.kadambini.finance_tracker.imports;

import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TradebookSpreadsheetTest {
    @Test
    void readsProtectedExcelOnlyWithTheWorkbookPassword() throws Exception {
        var password = "workbook-fixture";
        byte[] protectedFile;
        try (var book = new XSSFWorkbook(); var fs = new POIFSFileSystem(); var bytes = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("Orders");
            var header = sheet.createRow(1);
            var trade = sheet.createRow(2);
            var headers = List.of("Stock Symbol", "Order Date", "Buy/Sell", "Executed Quantity", "Average Price", "Exchange");
            var values = List.of("FIXTURE", "06/01/2026", "BUY", "2", "100.123456", "NSE");
            for (int index = 0; index < headers.size(); index++) {
                header.createCell(index).setCellValue(headers.get(index));
                trade.createCell(index).setCellValue(values.get(index));
            }
            var encryptor = new EncryptionInfo(EncryptionMode.agile).getEncryptor();
            encryptor.confirmPassword(password);
            try (var encrypted = encryptor.getDataStream(fs)) {
                book.write(encrypted);
            }
            fs.writeFilesystem(bytes);
            protectedFile = bytes.toByteArray();
        }

        var failure = assertThrows(ResponseStatusException.class, () -> TradebookSpreadsheet.read(
                new ByteArrayInputStream(protectedFile), "incorrect", ImportService.Source.GROWW, null));
        assertTrue(failure.getReason().contains("workbook password"));
        var result = TradebookSpreadsheet.read(new ByteArrayInputStream(protectedFile), password, ImportService.Source.GROWW, null);
        assertEquals(List.of(3), result.rowNumbers());
        assertTrue(result.csv().contains("FIXTURE,06/01/2026,BUY,2,100.123456,NSE"));
    }
}
