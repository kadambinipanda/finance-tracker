package com.kadambini.finance_tracker.imports;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class StatementReadersTest {
    @Test
    void acceptsTheStatementPasswordAndDistinguishesMissingAndRejectedPasswords() throws Exception {
        String path = "/api/v1/imports/statement/read";
        String password = " Sample+Statement#2026 ";
        MockMultipartFile file;
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                text(content, 30, 730, "Date");
                text(content, 205, 730, "Details");
                text(content, 380, 730, "Debit");
                text(content, 465, 730, "Credit");
                text(content, 530, 730, "Balance");
                text(content, 30, 700, "01/04/2025");
                text(content, 205, 700, "Sample payment");
                text(content, 381, 700, "52.75");
                text(content, 530, 700, "100.00");
            }
            var policy = new StandardProtectionPolicy("sample-owner", password, new AccessPermission());
            policy.setEncryptionKeyLength(256);
            document.protect(policy);
            file = new MockMultipartFile("file", "sample.pdf", "application/pdf", pdf(document));
        }

        var mvc = standaloneSetup(new ImportController(null)).build();
        mvc.perform(multipart(path).file(file))
                .andExpect(status().isBadRequest())
                .andExpect(status().reason("This PDF is password-protected. Enter the statement password from your bank."));
        mvc.perform(multipart(path).file(file).param("password", "wrong"))
                .andExpect(status().isBadRequest())
                .andExpect(status().reason("The password you entered did not open this PDF. Check the password instructions from your bank and try again."));
        mvc.perform(multipart(path).file(file).param("password", password))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].amount").value(-52.75));
    }

    @Test
    void readsValueDateAndPostDateLayoutWithWrappedDebitAndCreditDetails() throws Exception {
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                text(content, 30, 730, "Value Date");
                text(content, 90, 730, "Post Date");
                text(content, 205, 730, "Details");
                text(content, 293, 730, "Cheque No");
                text(content, 380, 730, "Debit");
                text(content, 465, 730, "Credit");
                text(content, 530, 730, "Balance");

                text(content, 151, 710, "DEP TFR");
                text(content, 30, 700, "01/04/2025");
                text(content, 90, 700, "02/04/2025");
                text(content, 151, 700, "UPI/CR/999900000001/Example");
                text(content, 312, 700, "-");
                text(content, 398, 700, "-");
                text(content, 464, 700, "12,000.00");
                text(content, 530, 700, "12,000.00");
                text(content, 151, 689, "example@bank");

                text(content, 151, 667, "WDL TFR");
                text(content, 30, 657, "03/04/2025");
                text(content, 90, 657, "03/04/2025");
                text(content, 151, 657, "UPI/DR/999900000002/Store");
                text(content, 312, 657, "-");
                text(content, 381, 657, "221.00");
                text(content, 476, 657, "-");
                text(content, 530, 657, "11,779.00");
            }
            var rows = StatementPdfReader.read(pdf(document), null);
            assertEquals(2, rows.size());
            assertEquals(LocalDate.of(2025, 4, 1), rows.getFirst().date());
            assertEquals(new BigDecimal("12000.00"), rows.getFirst().amount());
            assertEquals("DEP TFR UPI/CR/999900000001/Example example@bank", rows.getFirst().description());
            assertEquals("999900000001", rows.getFirst().reference());
            assertEquals(new BigDecimal("-221.00"), rows.getLast().amount());
            assertNull(rows.getLast().issue());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void readsSbiRowsWhenTheHeadingsAreStaggeredOrMissing(boolean textHeadings) throws Exception {
        try (var document = new PDDocument()) {
            for (int index = 0; index < 2; index++) {
                var page = new PDPage();
                document.addPage(page);
                try (var content = new PDPageContentStream(document, page)) {
                    if (textHeadings) {
                        text(content, 263, 737, "Ref No/");
                        text(content, 19, 729, "Value Date");
                        text(content, 68, 729, "Post Date");
                        text(content, 168, 729, "Details");
                        text(content, 263, 727, "Cheque");
                        text(content, 329, 721, "Debit");
                        text(content, 401, 721, "Credit");
                        text(content, 471, 729, "Balance");
                        text(content, 275, 717, "No");
                    }

                    text(content, 120, 704, index == 0 ? "DEP TFR" : "WDL TFR");
                    text(content, 19, 695, "01/04/2025");
                    text(content, 68, 695, "02/04/2025");
                    text(content, 120, 695, index == 0 ? "UPI/CR/999900000001/Example" : "UPI/DR/999900000002/Store");
                    text(content, 275, 695, "-");
                    text(content, 332, 695, index == 0 ? "-" : "221.00");
                    text(content, 401, 695, index == 0 ? "12,000.00" : "-");
                    text(content, 472, 695, index == 0 ? "13,997.27" : "13,776.27");
                    text(content, 120, 686, "example@bank");
                }
            }

            var rows = StatementPdfReader.read(pdf(document), null);
            assertEquals(2, rows.size());
            assertEquals(LocalDate.of(2025, 4, 1), rows.getFirst().date());
            assertEquals(new BigDecimal("12000.00"), rows.getFirst().amount());
            assertEquals("DEP TFR UPI/CR/999900000001/Example example@bank", rows.getFirst().description());
            assertEquals("999900000001", rows.getFirst().reference());
            assertEquals(new BigDecimal("-221.00"), rows.getLast().amount());
            assertEquals(2, rows.getLast().page());
            assertNull(rows.getLast().issue());
        }
    }

    @Test
    void readsIciciLayoutWithSerialNumbersDottedDatesAndRepeatingHeaders() throws Exception {
        try (var document = new PDDocument()) {
            for (int index = 0; index < 2; index++) {
                var page = new PDPage();
                document.addPage(page);
                try (var content = new PDPageContentStream(document, page)) {
                    text(content, 24, 720, "S No.");
                    text(content, 65, 720, "Transaction");
                    text(content, 74, 710, "Date");
                    text(content, 124, 720, "Cheque Number");
                    text(content, 241, 720, "Transaction Remarks");
                    text(content, 379, 720, "Withdrawal");
                    text(content, 384, 710, "Amount (INR)");
                    text(content, 461, 720, "Deposit");
                    text(content, 458, 710, "Amount (INR)");
                    text(content, 529, 720, "Balance");
                    text(content, 530, 710, "(INR)");

                    text(content, 192, 690, "sample" + index + "@bank", Standard14Fonts.FontName.HELVETICA_BOLD);
                    text(content, 29, 680, Integer.toString(index + 14));
                    text(content, 74, 680, index == 0 ? "02.01.2025" : "26.01.2025");
                    text(content, 192, 680, "UPI/sample@bank/UPI");
                    text(content, index == 0 ? 400 : 470, 680, index == 0 ? "5000.00" : "25.00");
                    text(content, 535, 680, index == 0 ? "8000.00" : "8025.00");
                    text(content, 192, 670, "Payment/99990000000" + (index + 3) + "/Example");
                    text(content, 210, 620, "Please call from your registered mobile number");
                }
            }
            var rows = StatementPdfReader.read(pdf(document), "");
            assertEquals(2, rows.size());
            assertEquals(new BigDecimal("-5000.00"), rows.getFirst().amount());
            assertEquals(LocalDate.of(2025, 1, 26), rows.getLast().date());
            assertEquals(new BigDecimal("25.00"), rows.getLast().amount());
            assertEquals(2, rows.getLast().page());
            assertEquals("999900000004", rows.getLast().reference());
            assertEquals("sample1@bank UPI/sample@bank/UPI Payment/999900000004/Example", rows.getLast().description());
        }
    }

    @Test
    void readsXlsAndXlsxAndAppliesMappedColumnsBelowTheHeader() throws Exception {
        for (boolean xlsx : List.of(false, true)) {
            var bytes = new ByteArrayOutputStream();
            try (var workbook = WorkbookFactory.create(xlsx)) {
                workbook.createSheet("Cover").createRow(0).createCell(0).setCellValue("Statement cover");
                var sheet = workbook.createSheet("Entries");
                sheet.createRow(0).createCell(0).setCellValue("Account statement");
                var header = sheet.createRow(2);
                header.createCell(0).setCellValue("Details");
                header.createCell(1).setCellValue("Paid out");
                header.createCell(2).setCellValue("Paid in");
                header.createCell(3).setCellValue("Effective date");
                var expense = sheet.createRow(3);
                expense.createCell(0).setCellValue("Store");
                expense.createCell(1).setCellValue(52.75);
                expense.createCell(3).setCellValue("02.01.2025");
                var income = sheet.createRow(4);
                income.createCell(0).setCellValue("Deposit");
                income.createCell(2).setCellValue(5000);
                income.createCell(3).setCellValue(LocalDate.of(2025, 1, 3).atStartOfDay());
                var format = workbook.createCellStyle();
                format.setDataFormat(workbook.createDataFormat().getFormat("dd/mm/yyyy"));
                income.getCell(3).setCellStyle(format);
                workbook.write(bytes);
            }
            var sheet = StatementSpreadsheet.read(new ByteArrayInputStream(bytes.toByteArray()), null, 1);
            assertEquals(List.of("Cover", "Entries"), sheet.sheets());
            var rows = StatementSpreadsheet.map(new StatementSpreadsheet.Mapping(3, 3, 0, 1, 2, null, null, null, sheet.rows()));
            assertEquals(2, rows.size());
            assertEquals(new BigDecimal("-52.75"), rows.getFirst().amount());
            assertEquals(new BigDecimal("5000"), rows.getLast().amount());
            assertEquals(LocalDate.of(2025, 1, 3), rows.getLast().date());
            assertTrue(rows.stream().allMatch(row -> row.issue() == null));
        }
    }

    private byte[] pdf(PDDocument document) throws IOException {
        var bytes = new ByteArrayOutputStream();
        document.save(bytes);
        return bytes.toByteArray();
    }

    private void text(PDPageContentStream content, float x, float y, String value) throws IOException {
        text(content, x, y, value, Standard14Fonts.FontName.HELVETICA);
    }

    private void text(PDPageContentStream content, float x, float y, String value, Standard14Fonts.FontName font) throws IOException {
        content.beginText();
        content.setFont(new PDType1Font(font), 9);
        content.newLineAtOffset(x, y);
        content.showText(value);
        content.endText();
    }
}
