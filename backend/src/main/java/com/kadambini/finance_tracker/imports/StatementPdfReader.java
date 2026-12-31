package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.BankReferences;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class StatementPdfReader {
    private static final int MAX_PAGES = 120;
    private static final int MAX_TRANSACTIONS = 5000;
    private static final int MAX_WORDS = 300_000;
    private static final Pattern DATE = Pattern.compile("\\d{1,4}[-/.]\\d{1,2}[-/.]\\d{2,4}|\\d{1,2}[-/][a-zA-Z]{3}[-/]\\d{2,4}");
    private static final Pattern AMOUNT = Pattern.compile("[+-]?\\d[\\d,]*(?:\\.\\d{1,4})?");
    private static final Set<String> DESCRIPTION_HEADERS = Set.of("details", "narration", "description", "particulars", "remarks");
    private static final Set<String> EMPTY_AMOUNTS = Set.of("", "-", "–", "—", "NA", "N/A");

    record Line(int number, int page, LocalDate date, String description, BigDecimal amount,
                String reference, String issue) {}

    private StatementPdfReader() {}

    static List<Line> read(byte[] contents, String password) {
        try (var document = Loader.loadPDF(contents, password == null ? "" : password)) {
            if (document.getNumberOfPages() > MAX_PAGES) {
                throw Api.invalid("Split statements longer than 120 pages into smaller files.");
            }
            if (!document.getCurrentAccessPermission().canExtractContent()) {
                throw Api.invalid("This PDF limits text extraction. Download an extractable statement from your bank.");
            }
            var text = new PositionedText();
            text.getText(document);
            return extract(text.lines);
        } catch (InvalidPasswordException exception) {
            throw Api.invalid(password == null || password.isEmpty()
                    ? "This PDF is password-protected. Enter the statement password from your bank."
                    : "The password you entered did not open this PDF. Check the password instructions from your bank and try again.");
        } catch (IOException exception) {
            throw Api.invalid("The PDF could not be read. Download the original statement from your bank.");
        }
    }

    private static List<Line> extract(List<TextLine> lines) {
        var result = new ArrayList<Line>();
        Columns columns = sbiColumns(lines);
        Draft draft = null;
        String leadingDetails = "";
        int page = 0;
        for (var line : lines) {
            if (line.page() != page) {
                finish(result, draft);
                draft = null;
                leadingDetails = "";
                page = line.page();
            }
            var header = Columns.detect(line.words());
            if (header != null) {
                finish(result, draft);
                draft = null;
                leadingDetails = "";
                columns = header;
                continue;
            }
            if (columns == null) {
                continue;
            }
            var first = line.words().getFirst();
            var lastDate = columns.requiresTwoDates() && !hasSbiDates(line.words())
                    ? null : leadingDate(line.words(), columns.descriptionEnd());
            var cells = columns.read(line.words(), lastDate);
            if (lastDate != null) {
                finish(result, draft);
                draft = new Draft(line.page(), lastDate.date(), leadingDetails);
                leadingDetails = "";
                draft.append(cells);
            } else if (columns.inDescription(first) && cells.amountsEmpty() && !pageMetadata(cells.description())
                    && (startsTransaction(cells.description()) || first.bold())) {
                finish(result, draft);
                draft = null;
                leadingDetails = cells.description();
            } else if (draft != null && columns.inDescription(first) && !pageMetadata(cells.description())) {
                draft.append(cells);
            } else if (draft != null && !cells.amountsEmpty() && first.middle() >= columns.descriptionEnd()) {
                draft.append(cells);
            }
        }
        finish(result, draft);
        if (result.isEmpty()) {
            throw Api.invalid(lines.isEmpty()
                    ? "No readable text was found. Download a PDF with selectable text or use an Excel statement."
                    : "The PDF contains text, but its transaction table could not be recognized. Try the bank's Excel statement if available.");
        }
        return List.copyOf(result);
    }

    private static Columns sbiColumns(List<TextLine> lines) {
        SbiRowLayout previous = null;
        for (int index = 0; index < lines.size(); index++) {
            var line = lines.get(index);
            var words = line.words();
            if (words.size() < 6 || !hasSbiDates(words)) {
                continue;
            }

            // SBI places a cheque reference, debit, credit and running balance after the narration.
            int tail = words.size() - 4;
            var reference = words.get(tail);
            var debit = words.get(tail + 1);
            var credit = words.get(tail + 2);
            var balance = words.get(tail + 3);
            boolean debitRow = AMOUNT.matcher(debit.text()).matches() && dash(credit.text());
            boolean creditRow = dash(debit.text()) && AMOUNT.matcher(credit.text()).matches();
            if ((!debitRow && !creditRow) || !dash(reference.text()) || !AMOUNT.matcher(balance.text()).matches()) {
                continue;
            }

            String details = detailsText(words.subList(2, tail));
            if (index > 0 && lines.get(index - 1).page() == line.page()) {
                var above = lines.get(index - 1).words();
                if (above.getFirst().left() >= words.get(1).right() && above.getFirst().right() < reference.left()) {
                    details = detailsText(above) + " " + details;
                }
            }
            boolean incoming = details.contains(" dep tfr ") || details.contains(" upi cr ");
            boolean outgoing = details.contains(" wdl tfr ") || details.contains(" upi dr ");
            if (incoming == outgoing || incoming != creditRow) {
                continue;
            }

            var layout = new SbiRowLayout(words.get(1).right(), reference.middle(),
                    debit.middle(), credit.middle(), balance.middle());
            if (layout.debit() - layout.reference() < 12 || layout.credit() - layout.debit() < 12
                    || layout.balance() - layout.credit() < 12) {
                continue;
            }
            if (previous != null && previous.agreesWith(layout)) {
                return previous.columns();
            }
            previous = layout;
        }
        return null;
    }

    private static boolean hasSbiDates(List<Word> words) {
        return words.size() >= 2 && DATE.matcher(words.getFirst().text()).matches()
                && DATE.matcher(words.get(1).text()).matches();
    }

    private static String detailsText(List<Word> words) {
        return " " + normal(words.stream().map(Word::text).collect(java.util.stream.Collectors.joining(" "))) + " ";
    }

    private static boolean dash(String text) {
        return text.equals("-") || text.equals("–") || text.equals("—");
    }

    private static DatedWord leadingDate(List<Word> words, float descriptionEnd) {
        int start = words.size() > 1 && words.getFirst().text().matches("\\d{1,5}") ? 1 : 0;
        var value = words.get(start);
        if (value.middle() >= descriptionEnd || !DATE.matcher(value.text()).matches()) {
            return null;
        }
        int lastDate = start + 1 < words.size() && words.get(start + 1).middle() < descriptionEnd
                && DATE.matcher(words.get(start + 1).text()).matches() ? start + 1 : start;
        try {
            return new DatedWord(CsvFiles.date(value.text()), lastDate);
        } catch (IllegalArgumentException | DateTimeParseException exception) {
            return new DatedWord(null, lastDate);
        }
    }

    private static void finish(List<Line> output, Draft draft) {
        if (draft == null) {
            return;
        }
        if (output.size() == MAX_TRANSACTIONS) {
            throw Api.invalid("Split statements with more than 5,000 transactions into smaller files.");
        }
        output.add(draft.finish(output.size() + 1));
    }

    private static boolean startsTransaction(String line) {
        String label = normal(line);
        return label.matches("(?:dep tfr|wdl tfr|debit achdr|credit achcr|debit trxn|credit trxn|cash withdrawal|cash deposit)(?: .*)?");
    }

    private static boolean pageMetadata(String line) {
        return normal(line).matches("(?:page (?:no )?\\d+|statement from(?: .*)?|opening balance(?: .*)?"
                + "|closing balance(?: .*)?|www(?: .*)?|please call(?: .*)?|never share(?: .*)?|customer care(?: .*)?)");
    }

    private static String normal(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip();
    }

    private static BigDecimal amount(String cell) {
        var text = cell.strip().toUpperCase(Locale.ROOT);
        if (EMPTY_AMOUNTS.contains(text)) {
            return BigDecimal.ZERO;
        }
        text = text.replaceFirst("^(?:₹|INR|RS\\.?)\\s*", "").strip()
                .replaceFirst("\\s*(?:CR|DR)$", "").strip();
        if (!AMOUNT.matcher(text).matches()) {
            throw new IllegalArgumentException("Review the debit and credit amounts in the statement.");
        }
        return new BigDecimal(text.replace(",", "")).abs();
    }

    private record Word(String text, float left, float right, boolean bold) {
        float middle() {
            return (left + right) / 2;
        }
    }

    private record TextLine(int page, List<Word> words) {}
    private record DatedWord(LocalDate date, int index) {}

    private record SbiRowLayout(float postDateEnd, float reference, float debit, float credit, float balance) {
        boolean agreesWith(SbiRowLayout other) {
            float tolerance = (credit - debit) / 3;
            return Math.abs(postDateEnd - other.postDateEnd) < tolerance
                    && Math.abs(reference - other.reference) < tolerance
                    && Math.abs(debit - other.debit) < tolerance
                    && Math.abs(credit - other.credit) < tolerance
                    && Math.abs(balance - other.balance) < tolerance;
        }

        Columns columns() {
            return new Columns(postDateEnd, reference - (credit - debit) / 4,
                    (reference + debit) / 2, (debit + credit) / 2, (credit + balance) / 2, true, false, true);
        }
    }

    private record Cells(String description, String reference, String debit, String credit) {
        boolean amountsEmpty() {
            return debit.isBlank() && credit.isBlank();
        }
    }

    private record Columns(float descriptionStart, float descriptionEnd, float amountsStart,
                           float amountDivider, float balanceStart, boolean debitFirst, boolean referenceBeforeDetails,
                           boolean requiresTwoDates) {
        static Columns detect(List<Word> words) {
            var details = find(words, DESCRIPTION_HEADERS);
            var debit = find(words, Set.of("debit", "withdrawal", "withdrawals"));
            var credit = find(words, Set.of("credit", "deposit", "deposits"));
            if (details == null || debit == null || credit == null) {
                return null;
            }
            var balance = find(words, Set.of("balance"));
            var reference = find(words, Set.of("ref", "reference", "cheque", "check", "chq"));
            var first = debit.middle() < credit.middle() ? debit : credit;
            var second = first == debit ? credit : debit;
            float amountGap = second.middle() - first.middle();
            if (details.middle() >= first.middle() || amountGap < 5 || (balance != null && balance.middle() <= second.middle())) {
                return null;
            }
            boolean referenceAfter = reference != null && reference.middle() > details.middle();
            float amountsStart = referenceAfter
                    ? (reference.middle() + first.middle()) / 2 : first.middle() - amountGap * 0.55f;
            float detailsEnd = referenceAfter
                    ? reference.middle() - amountGap * 0.25f : amountsStart;
            var description = details;
            var preceding = words.stream().filter(word -> word.right() <= description.left())
                    .max(Comparator.comparing(Word::right)).orElse(null);
            float descriptionHeadingStart = preceding != null && normal(preceding.text()).equals("transaction")
                    && description.left() - preceding.right() < amountGap * 0.2f ? preceding.left() : description.left();
            float leftDateEnd = words.stream().filter(word -> word.right() <= descriptionHeadingStart)
                    .map(Word::right).max(Float::compare).orElse(details.left());
            float balanceStart = balance == null ? Float.POSITIVE_INFINITY : (second.middle() + balance.middle()) / 2;
            return new Columns(leftDateEnd - amountGap * 0.1f, detailsEnd, amountsStart,
                    (first.middle() + second.middle()) / 2, balanceStart, first == debit,
                    reference != null && !referenceAfter, false);
        }

        private static Word find(List<Word> words, Set<String> names) {
            return words.stream().filter(word -> java.util.Arrays.stream(normal(word.text()).split(" "))
                    .anyMatch(names::contains)).findFirst().orElse(null);
        }

        boolean inDescription(Word word) {
            return word.middle() >= descriptionStart && word.middle() < descriptionEnd;
        }

        Cells read(List<Word> words, DatedWord lastDate) {
            var details = new ArrayList<String>();
            var reference = new ArrayList<String>();
            var firstAmount = new ArrayList<String>();
            var secondAmount = new ArrayList<String>();
            int start = lastDate == null ? 0 : lastDate.index() + 1;
            for (var word : words.subList(start, words.size())) {
                float x = word.middle();
                if (x >= balanceStart) {
                    continue;
                }
                if (x >= amountDivider) {
                    secondAmount.add(word.text());
                } else if (x >= amountsStart) {
                    firstAmount.add(word.text());
                } else if (x >= descriptionEnd || (referenceBeforeDetails && x < descriptionStart)) {
                    reference.add(word.text());
                } else if (x >= descriptionStart || lastDate != null) {
                    details.add(word.text());
                }
            }
            String first = String.join(" ", firstAmount);
            String second = String.join(" ", secondAmount);
            return new Cells(String.join(" ", details), String.join(" ", reference),
                    debitFirst ? first : second, debitFirst ? second : first);
        }
    }

    private static final class Draft {
        private final int page;
        private final LocalDate date;
        private final List<String> details = new ArrayList<>();
        private final List<String> references = new ArrayList<>();
        private final List<String> debits = new ArrayList<>();
        private final List<String> credits = new ArrayList<>();

        Draft(int page, LocalDate date, String firstDetails) {
            this.page = page;
            this.date = date;
            if (!firstDetails.isBlank()) {
                details.add(firstDetails);
            }
        }

        void append(Cells cells) {
            if (!cells.description().isBlank()) details.add(cells.description());
            if (!cells.reference().isBlank()) references.add(cells.reference());
            if (!cells.debit().isBlank()) debits.add(cells.debit());
            if (!cells.credit().isBlank()) credits.add(cells.credit());
        }

        Line finish(int number) {
            String description = String.join(" ", details).strip();
            String explicitReference = String.join("", references).strip();
            String reference = BankReferences.paymentIn(description);
            if (reference == null && explicitReference.matches("[a-zA-Z0-9/-]{6,100}")) {
                reference = explicitReference;
            }
            String display = description.substring(0, Math.min(255, description.length()));
            try {
                BigDecimal debit = amount(String.join(" ", debits));
                BigDecimal credit = amount(String.join(" ", credits));
                if (date == null || display.isBlank() || (debit.signum() == 0) == (credit.signum() == 0)) {
                    throw new IllegalArgumentException("Review the date, details and debit or credit amount.");
                }
                return new Line(number, page, date, display, credit.subtract(debit), reference, null);
            } catch (IllegalArgumentException exception) {
                return new Line(number, page, date, display, null, reference, exception.getMessage());
            }
        }
    }

    private static final class PositionedText extends PDFTextStripper {
        private final List<TextLine> lines = new ArrayList<>();
        private final List<Word> current = new ArrayList<>();
        private int words;

        PositionedText() throws IOException {
            setSortByPosition(true);
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) {
            if (positions.isEmpty() || text.isBlank()) {
                return;
            }
            if (++words > MAX_WORDS) {
                throw Api.invalid("The statement contains too much text. Split the PDF into smaller files.");
            }
            float left = positions.getFirst().getXDirAdj();
            var last = positions.getLast();
            String font = positions.getFirst().getFont().getName();
            boolean bold = font != null && font.toLowerCase(Locale.ROOT).contains("bold");
            current.add(new Word(text.strip(), left, last.getXDirAdj() + last.getWidthDirAdj(), bold));
        }

        @Override
        protected void writeLineSeparator() {
            flushLine();
        }

        @Override
        protected void endPage(PDPage page) {
            flushLine();
        }

        private void flushLine() {
            if (!current.isEmpty()) {
                current.sort(Comparator.comparing(Word::left));
                lines.add(new TextLine(getCurrentPageNo(), List.copyOf(current)));
                current.clear();
            }
        }
    }
}
