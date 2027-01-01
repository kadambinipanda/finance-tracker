package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.categories.CategoryService;
import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Fingerprint;
import com.kadambini.finance_tracker.common.Money;
import com.kadambini.finance_tracker.common.UserWriteLock;
import com.kadambini.finance_tracker.portfolio.AmfiDirectory;
import com.kadambini.finance_tracker.portfolio.InstrumentService;
import com.kadambini.finance_tracker.portfolio.PortfolioMath;
import com.kadambini.finance_tracker.portfolio.PortfolioService;
import com.kadambini.finance_tracker.transactions.LedgerService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.apache.commons.csv.CSVRecord;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
class ImportService {
    enum Source { GENERIC, ZERODHA, GROWW, BANK_STATEMENT }
    enum State { READY, DUPLICATE, ERROR }
    enum Status { PREVIEW, COMMITTED, FAILED, UNDONE }

    record Upload(@NotNull Source source, @NotBlank String csv) {}
    record Mapping(List<String> headers, Map<String, String> suggested) {}

    record Input(@NotNull Source source, @NotBlank String csv, @NotNull Map<String, String> mapping,
                 Long accountId, Long incomeCategoryId, Long expenseCategoryId, InstrumentService.Exchange stockExchange) {}

    record StatementInput(@NotNull Long accountId, Long incomeCategoryId, Long expenseCategoryId,
                          @NotEmpty @Size(max = 5000) List<@NotNull @Valid StatementRow> rows) {}

    record StatementRow(@Positive int number, LocalDate date, @Size(max = 255) String description,
                        BigDecimal amount, @Size(max = 100) String reference, Long otherAccountId,
                        Long categoryId, @Size(max = 255) String issue, CategoryService.Kind type) {}

    record Row(int number, State state, String message, LedgerService.Input transaction,
               PortfolioService.Input investment, String code, String hash,
               LedgerService.StatementTransfer statementTransfer, String legacyHash,
               InstrumentService.Input newInstrument, String tradeReference) {
        Row(int number, State state, String message, LedgerService.Input transaction,
            PortfolioService.Input investment, String code, String hash) {
            this(number, state, message, transaction, investment, code, hash, null, null, null, null);
        }

        Row(int number, State state, String message, LedgerService.Input transaction,
            PortfolioService.Input investment, String code, String hash, LedgerService.StatementTransfer statementTransfer, String legacyHash) {
            this(number, state, message, transaction, investment, code, hash, statementTransfer, legacyHash, null, null);
        }

        Row mark(State state, String message) {
            return new Row(number, state, message, transaction, investment, code, hash, statementTransfer, legacyHash, newInstrument, tradeReference);
        }
    }

    record Batch(long id, Source source, Status status, int totalRows, int importedRows, int duplicateRows) {}
    record History(long id, Source source, Status status, int importedRows, java.time.OffsetDateTime createdAt) {}
    record Preview(Batch batch, List<Row> rows) {}
    record StoredRows(List<Row> rows) {}
    private record StatementCheck(List<Row> rows, Map<String, LedgerService.StatementLeg> matches) {}

    private static final String COLUMNS = "id, source, status, total_rows, imported_rows, duplicate_rows";
    private static final Set<String> COMPLETED = Set.of("COMPLETE", "COMPLETED", "EXECUTED", "FILLED", "TRADED",
            "SUCCESS", "SUCCESSFUL", "DELIVERED", "PROCESSED", "SETTLED");

    private final JdbcClient db;
    private final JsonMapper json;
    private final LedgerService ledger;
    private final PortfolioService portfolio;
    private final InstrumentService instruments;
    private final AmfiDirectory amfi;
    private final UserWriteLock lock;

    ImportService(JdbcClient db, JsonMapper json, LedgerService ledger, PortfolioService portfolio,
                  InstrumentService instruments, UserWriteLock lock, AmfiDirectory amfi) {
        this.db = db;
        this.json = json;
        this.ledger = ledger;
        this.portfolio = portfolio;
        this.instruments = instruments;
        this.amfi = amfi;
        this.lock = lock;
    }

    Mapping mapping(Upload upload) {
        if (upload.source() == Source.BANK_STATEMENT) {
            throw Api.invalid("Choose the bank statement importer for PDF or Excel files.");
        }
        var headers = CsvFiles.read(upload.csv(), true).headers();
        return new Mapping(headers, CsvFiles.mapping(upload.source(), headers));
    }

    @Transactional
    public Preview preview(long user, Input input) {
        if (input.source() == Source.BANK_STATEMENT) {
            throw Api.invalid("Choose the bank statement importer for PDF or Excel files.");
        }
        var csv = CsvFiles.read(input.csv(), false);
        boolean cash = input.source() == Source.GENERIC;
        var fields = cash ? List.of("date", "amount", "description") : List.of("date", "type", "units", "price");
        if (fields.stream().anyMatch(field -> input.mapping().get(field) == null || !csv.headers().contains(input.mapping().get(field)))
                || input.mapping().values().stream().filter(Objects::nonNull)
                .anyMatch(column -> !column.isBlank() && !csv.headers().contains(column))) {
            throw Api.invalid("Map all required fields to columns in this file.");
        }
        if (!cash && List.of("code", "schemeCode", "isin", "name").stream().map(input.mapping()::get)
                .noneMatch(column -> column != null && !column.isBlank())) {
            throw Api.invalid("Map a trading symbol, AMFI scheme code, ISIN or fund name.");
        }
        if (cash) {
            if (input.accountId() == null) {
                throw Api.invalid("Select the account for these transactions.");
            }
            ledger.validateImportReferences(user, input.accountId(), categories(input.incomeCategoryId(),
                    input.expenseCategoryId()));
        }

        // Zerodha's external equity export may omit the unused trailing expiry field from each data row.
        var lastColumn = csv.headers().getLast();
        boolean missingExpiryAllowed = input.source() == Source.ZERODHA && CsvFiles.headerKey(lastColumn).equals("expiry date")
                && !input.mapping().containsValue(lastColumn);
        java.util.function.Predicate<CSVRecord> matchesHeader = row -> row.isConsistent()
                || (missingExpiryAllowed && row.size() == csv.headers().size() - 1);
        var catalogue = cash ? null : new BrokerInstruments(user, instruments, amfi, csv.records().stream()
                .filter(matchesHeader).map(row -> BrokerInstruments.reference(input.source(), row, input.mapping()))
                .toList(), input.stockExchange());
        var parsed = new ArrayList<Row>();
        for (CSVRecord row : csv.records()) {
            int recordNumber = Math.toIntExact(row.getRecordNumber() + 1);
            try {
                if (!matchesHeader.test(row)) {
                    throw new IllegalArgumentException("The row does not match the CSV header.");
                }
                parsed.add(cash ? cash(input, row, recordNumber) : investment(input, row, recordNumber, catalogue));
            } catch (IllegalArgumentException | ResponseStatusException exception) {
                String message = exception instanceof ResponseStatusException problem ? problem.getReason()
                        : exception.getMessage();
                parsed.add(new Row(recordNumber, State.ERROR, message, null, null, null, null));
            }
        }
        var seen = new HashSet<>(existing(user, input.source(), hashes(parsed)));
        var checked = parsed.stream().map(row -> row.state() == State.READY && !seen.add(row.hash())
                ? row.mark(State.DUPLICATE, "This row is already recorded.") : row).toList();
        if (!cash) {
            checked = checkTrades(user, checked);
        }
        return savePreview(user, input.source(), checked);
    }

    @Transactional
    public Preview previewStatement(long user, StatementInput input) {
        var accounts = input.rows().stream().map(StatementRow::otherAccountId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (!accounts.add(input.accountId())) {
            throw Api.invalid("Choose a different account for a self-transfer.");
        }
        var categories = categories(input.incomeCategoryId(), input.expenseCategoryId());
        var occurrences = new HashMap<String, Integer>();
        var rows = input.rows().stream().map(row -> statementRow(input.accountId(), categories, row, occurrences)).toList();
        ledger.validateStatementReferences(user, accounts, cashRows(rows));
        return savePreview(user, Source.BANK_STATEMENT, checkStatement(user, input.accountId(), rows).rows());
    }

    private Preview savePreview(long user, Source source, List<Row> checked) {
        int duplicates = (int) checked.stream().filter(row -> row.state() == State.DUPLICATE).count();
        var batch = db.sql("""
                INSERT INTO import_batches (user_id, source, total_rows, duplicate_rows)
                VALUES (:user, :source, :rows, :duplicates) RETURNING
                """ + COLUMNS).param("user", user).param("source", source.name()).param("rows", checked.size())
                .param("duplicates", duplicates).query(Batch.class).single();
        db.sql("""
                INSERT INTO import_previews (user_id, batch_id, rows) VALUES (:user, :batch, CAST(:preview AS jsonb))
                """).param("user", user).param("batch", batch.id()).param("preview", json.writeValueAsString(new StoredRows(checked)))
                .update();
        return new Preview(batch, checked);
    }

    @Transactional
    public Batch commit(long user, long batchId) {
        lock.acquire(user);
        var batch = db.sql("SELECT " + COLUMNS + " FROM import_batches WHERE user_id = :user AND id = :batch FOR UPDATE")
                .param("user", user).param("batch", batchId).query(Batch.class).optional()
                .orElseThrow(() -> Api.missing("Import batch"));
        if (batch.status() != Status.PREVIEW) {
            throw Api.conflict("This batch was already committed.");
        }
        var data = db.sql("SELECT rows::text FROM import_previews WHERE user_id = :user AND batch_id = :batch")
                .param("user", user).param("batch", batchId).query(String.class).single();
        var candidates = json.readValue(data, StoredRows.class).rows().stream().filter(row -> row.state() == State.READY).toList();
        int imported;
        if (batch.source() == Source.BANK_STATEMENT) {
            imported = commitStatement(user, batchId, candidates);
        } else {
            imported = commitCsv(user, batch, candidates);
        }
        db.sql("DELETE FROM import_previews WHERE user_id = :user AND batch_id = :batch")
                .param("user", user).param("batch", batchId).update();
        return db.sql("""
                UPDATE import_batches SET status = 'COMMITTED', imported_rows = :imported, duplicate_rows = :duplicates
                WHERE user_id = :user AND id = :batch RETURNING
                """ + COLUMNS).param("user", user).param("batch", batchId).param("imported", imported)
                .param("duplicates", batch.duplicateRows() + candidates.size() - imported).query(Batch.class).single();
    }

    @Transactional
    public void undo(long user, long batchId) {
        lock.acquire(user);
        var batch = db.sql("SELECT " + COLUMNS + " FROM import_batches WHERE user_id = :user AND id = :batch FOR UPDATE")
                .param("user", user).param("batch", batchId).query(Batch.class).optional().orElseThrow(() -> Api.missing("Import batch"));
        if (batch.status() != Status.COMMITTED || (batch.source() != Source.GENERIC && batch.source() != Source.BANK_STATEMENT)) {
            throw Api.conflict("Choose a committed bank or cash import to undo.");
        }
        record UndoCheck(int rows, int logicalCount, boolean changed) {}
        var check = db.sql("""
                WITH own AS (SELECT * FROM transactions WHERE user_id = :user AND import_batch_id = :batch),
                groups AS (SELECT transfer_group, count(*) AS legs, count(dedupe_hash) AS "references"
                    FROM own WHERE transfer_group IS NOT NULL GROUP BY transfer_group)
                SELECT (SELECT count(*) FROM own) AS rows,
                    ((SELECT count(*) FROM own WHERE transfer_group IS NULL) + (SELECT count(*) FROM groups)) AS logical_count,
                    (EXISTS (SELECT 1 FROM groups WHERE legs <> 2 OR "references" <> 1)
                     OR EXISTS (SELECT 1 FROM transaction_audit a JOIN own t ON t.id = a.transaction_id WHERE a.user_id = :user)) AS changed
                """).param("user", user).param("batch", batchId).query(UndoCheck.class).single();
        if (check.logicalCount() != batch.importedRows() || check.changed()) {
            throw Api.conflict("This batch has edited, deleted or reconciled entries. Review those transactions individually.");
        }
        db.sql("""
                INSERT INTO transaction_audit (user_id, transaction_id, operation, before_state)
                SELECT user_id, id, 'DELETE', to_jsonb(t) FROM transactions t WHERE user_id = :user AND import_batch_id = :batch
                """).param("user", user).param("batch", batchId).update();
        int removed = db.sql("DELETE FROM transactions WHERE user_id = :user AND import_batch_id = :batch")
                .param("user", user).param("batch", batchId).update();
        if (removed != check.rows()) throw Api.conflict("The import changed. Review it again before undoing it.");
        db.sql("UPDATE import_batches SET status = 'UNDONE' WHERE user_id = :user AND id = :batch")
                .param("user", user).param("batch", batchId).update();
    }

    Api.Page<History> history(long user, int page, int size) {
        int offset = Api.Page.offset(page, size);
        var entries = db.sql("""
                SELECT id, source, status, imported_rows, created_at FROM import_batches
                WHERE user_id = :user AND status IN ('COMMITTED', 'UNDONE') ORDER BY id DESC LIMIT :size OFFSET :offset
                """).param("user", user).param("size", size).param("offset", offset).query(History.class).list();
        long total = db.sql("SELECT count(*) FROM import_batches WHERE user_id = :user AND status IN ('COMMITTED', 'UNDONE')")
                .param("user", user).query(Long.class).single();
        return new Api.Page<>(entries, page, size, total);
    }

    private int commitCsv(long user, Batch batch, List<Row> candidates) {
        if (batch.source() != Source.GENERIC) {
            candidates = resolveInstruments(batch.source(), candidates);
            var isins = candidates.stream().map(row -> row.investment().stockIsin())
                    .filter(Objects::nonNull).collect(Collectors.toSet());
            var positions = instruments.importedStockPositions(user, isins);
            for (var row : candidates) {
                var trade = row.investment();
                if (trade.stockIsin() == null) continue;
                var previous = positions.getOrDefault(trade.stockIsin(), List.of());
                if (!previous.isEmpty() && !previous.equals(List.of(trade.instrumentId()))) {
                    throw Api.conflict("The holding for a stock changed. Preview the file again before committing.");
                }
            }
        }
        var seen = new HashSet<>(existing(user, batch.source(), hashes(candidates)));
        var ready = candidates.stream().filter(row -> seen.add(row.hash())).toList();
        if (batch.source() == Source.GENERIC && !ready.isEmpty()) {
            var first = ready.getFirst().transaction();
            var categories = new LinkedHashMap<CategoryService.Kind, Long>();
            ready.forEach(row -> categories.put(row.transaction().type(), row.transaction().categoryId()));
            ledger.validateImportReferences(user, first.accountId(), categories);
            ready.forEach(row -> ledger.insertCash(user, row.transaction(), batch.id()));
        } else if (batch.source() != Source.GENERIC) {
            portfolio.validateTrades(user, ready.stream().map(Row::investment).toList());
            ready.stream().sorted(Comparator.comparing(row -> row.investment().date()))
                    .forEach(row -> portfolio.insert(user, row.investment(), batch.id(), row.hash()));
        }
        return ready.size();
    }

    private List<Row> resolveInstruments(Source source, List<Row> candidates) {
        var imports = new LinkedHashMap<InstrumentService.Key, InstrumentService.Input>();
        candidates.stream().map(Row::newInstrument).filter(Objects::nonNull).forEach(input -> imports.putIfAbsent(input.key(), input));
        if (imports.isEmpty()) return candidates;
        var resolved = instruments.ensureImported(imports.values());
        return candidates.stream().map(row -> {
            if (row.newInstrument() == null) return row;
            var instrument = resolved.get(row.newInstrument().key());
            var investment = row.investment().withInstrument(instrument.id());
            return new Row(row.number(), State.READY, null, null, investment, instrument.code(),
                    tradeHash(source, investment, row.tradeReference()));
        }).toList();
    }

    private Row statementRow(long account, Map<CategoryService.Kind, Long> categories, StatementRow input,
                             Map<String, Integer> occurrences) {
        if (input.issue() != null || input.date() == null || input.description() == null
                || input.description().isBlank() || input.amount() == null) {
            return new Row(input.number(), State.ERROR, input.issue() == null ? "Review this statement row." : input.issue(),
                    null, null, null, null);
        }
        try {
            var amount = Money.positive(input.amount().abs());
            boolean credit = input.amount().signum() > 0;
            var direction = credit ? CategoryService.Kind.INCOME : CategoryService.Kind.EXPENSE;
            var type = input.type() == null ? direction : input.type();
            if ((type == CategoryService.Kind.INCOME) != credit || (input.otherAccountId() != null && input.type() != null)) {
                throw Api.invalid("Choose a classification that matches the statement row's direction.");
            }
            var reference = input.reference() == null || input.reference().isBlank() ? null
                    : Fingerprint.of("bank reference", input.reference().strip().toUpperCase(Locale.ROOT));
            if (input.otherAccountId() != null) {
                long from = credit ? input.otherAccountId() : account;
                long to = credit ? account : input.otherAccountId();
                var transfer = new LedgerService.Transfer(from, to, amount, input.date(), input.description().strip(), null);
                var referenceOrDescription = reference == null ? normalize(input.description()) : reference;
                var base = Fingerprint.of("statement transfer", account, from, to,
                        reference == null ? input.date() : "reference", amount, referenceOrDescription);
                var hash = reference == null ? occurrence(base, occurrences) : base;
                var statement = new LedgerService.StatementTransfer(account, transfer, hash, reference);
                return new Row(input.number(), State.READY, null, null, null, null, hash, statement, null);
            }
            var category = input.categoryId() == null ? categories.get(type) : input.categoryId();
            if (category == null) {
                throw Api.invalid("Choose a category for " + type.name().toLowerCase(Locale.ROOT) + " rows.");
            }
            var cash = new LedgerService.Input(account, category, amount, type, input.date(), input.description().strip(), null, null);
            var base = ledger.fingerprint(cash);
            var hash = reference == null ? occurrence(base, occurrences)
                    : Fingerprint.of("statement cash", account, direction, input.date(), amount, reference);
            return new Row(input.number(), State.READY, null, cash, null, null, hash, null, reference == null ? null : base);
        } catch (ResponseStatusException exception) {
            return new Row(input.number(), State.ERROR, exception.getReason(), null, null, null, null);
        }
    }

    private String occurrence(String base, Map<String, Integer> occurrences) {
        int ordinal = occurrences.merge(base, 1, Integer::sum);
        return ordinal == 1 ? base : Fingerprint.of("statement occurrence", base, ordinal);
    }

    private String normalize(String description) {
        return description.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private StatementCheck checkStatement(long user, long account, List<Row> input) {
        var hashes = new HashSet<>(hashes(input));
        input.stream().map(Row::legacyHash).filter(Objects::nonNull).forEach(hashes::add);
        var existing = ledger.existingHashes(user, hashes);
        var seen = new HashSet<>(existing);
        var transfers = input.stream().map(Row::statementTransfer).filter(Objects::nonNull).toList();
        var legs = ledger.statementLegs(user, account, transfers);
        var byLocation = legs.stream().collect(Collectors.groupingBy(LedgerService.StatementLeg::key));
        var byReference = legs.stream().filter(leg -> leg.reference() != null)
                .collect(Collectors.groupingBy(LedgerService.StatementLeg::reference));
        var matches = new LinkedHashMap<String, LedgerService.StatementLeg>();
        var usedLegs = new HashSet<Long>();
        var checked = new ArrayList<Row>();

        for (var row : input) {
            if (row.state() != State.READY) {
                checked.add(row);
                continue;
            }
            if (row.legacyHash() != null && existing.contains(row.legacyHash()) || !seen.add(row.hash())) {
                checked.add(row.mark(State.DUPLICATE, "This row is already recorded."));
                continue;
            }
            var transfer = row.statementTransfer();
            if (transfer == null) {
                checked.add(row);
                continue;
            }
            var key = transfer.key();
            var referenced = transfer.reference() == null ? List.<LedgerService.StatementLeg>of()
                    : byReference.getOrDefault(transfer.reference(), List.of()).stream().filter(leg ->
                    leg.otherAccount() == key.otherAccount() && leg.direction() == key.direction()
                            && leg.amount().compareTo(key.amount()) == 0).toList();
            var unrecorded = byLocation.getOrDefault(key, List.of()).stream()
                    .filter(leg -> leg.hash() == null && !usedLegs.contains(leg.id())).toList();
            var candidates = referenced.isEmpty() ? unrecorded : referenced;
            if (candidates.size() > 1) {
                checked.add(row.mark(State.ERROR, "Multiple ledger transfers match this row. Review it in Transactions."));
            } else if (candidates.size() == 1) {
                var leg = candidates.getFirst();
                if (leg.hash() != null || usedLegs.contains(leg.id())) {
                    checked.add(row.mark(State.DUPLICATE, "This transfer is already recorded."));
                } else if (transfer.reference() != null && leg.reference() != null && !transfer.reference().equals(leg.reference())) {
                    checked.add(row.mark(State.ERROR, "An existing transfer matches the amount and date with a different reference. Review it in Transactions."));
                } else {
                    usedLegs.add(leg.id());
                    matches.put(row.hash(), leg);
                    checked.add(row.mark(State.READY, "Matches the other side of an existing self-transfer."));
                }
            } else {
                checked.add(row);
            }
        }
        return new StatementCheck(checked, matches);
    }

    private int commitStatement(long user, long batch, List<Row> candidates) {
        if (candidates.isEmpty()) {
            return 0;
        }
        var first = candidates.getFirst();
        long account = first.transaction() == null ? first.statementTransfer().statementAccount() : first.transaction().accountId();
        var checked = checkStatement(user, account, candidates);
        if (checked.rows().stream().anyMatch(row -> row.state() == State.ERROR)) {
            throw Api.conflict("The transfer matches changed. Preview the statement again before committing.");
        }
        var ready = checked.rows().stream().filter(row -> row.state() == State.READY).toList();
        var accounts = new HashSet<Long>();
        accounts.add(account);
        ready.stream().map(Row::statementTransfer).filter(Objects::nonNull)
                .forEach(transfer -> accounts.add(transfer.key().otherAccount()));
        ledger.validateStatementReferences(user, accounts, cashRows(ready));
        for (var row : ready) {
            var match = checked.matches().get(row.hash());
            if (row.transaction() != null) {
                ledger.insertCash(user, row.transaction(), batch, row.hash());
            } else if (match != null) {
                ledger.recordStatementLeg(user, batch, match, row.statementTransfer());
            } else {
                ledger.insertStatementTransfer(user, row.statementTransfer(), batch);
            }
        }
        return ready.size();
    }

    private List<LedgerService.Input> cashRows(List<Row> rows) {
        return rows.stream().map(Row::transaction).filter(Objects::nonNull).toList();
    }

    private List<Row> checkTrades(long user, List<Row> rows) {
        var groups = rows.stream().filter(row -> row.state() == State.READY)
                .collect(Collectors.groupingBy(row -> row.investment().instrumentId()));
        var errors = new LinkedHashMap<Long, String>();
        // Validate the batch first to keep the usual path to one scoped investment query.
        try {
            portfolio.validateTrades(user, groups.values().stream().flatMap(Collection::stream).map(Row::investment).toList());
        } catch (ResponseStatusException exception) {
            groups.forEach((id, trades) -> {
                try {
                    portfolio.validateTrades(user, trades.stream().map(Row::investment).toList());
                } catch (ResponseStatusException problem) {
                    errors.put(id, problem.getReason());
                }
            });
        }
        return rows.stream().map(row -> row.state() == State.READY && errors.containsKey(row.investment().instrumentId())
                ? row.mark(State.ERROR, errors.get(row.investment().instrumentId())) : row).toList();
    }

    private Row cash(Input input, CSVRecord row, int number) {
        var map = input.mapping();
        var amount = CsvFiles.number(CsvFiles.value(row, map, "amount"));
        var rawType = CsvFiles.value(row, map, "type").toUpperCase(Locale.ROOT);
        var type = switch (rawType) {
            case "", "AMOUNT" -> amount.signum() < 0 ? CategoryService.Kind.EXPENSE : CategoryService.Kind.INCOME;
            case "INCOME", "CREDIT", "CR", "DEPOSIT" -> CategoryService.Kind.INCOME;
            case "EXPENSE", "DEBIT", "DR", "WITHDRAWAL" -> CategoryService.Kind.EXPENSE;
            default -> throw new IllegalArgumentException("Use an income, expense, credit or debit type.");
        };
        var category = type == CategoryService.Kind.INCOME ? input.incomeCategoryId() : input.expenseCategoryId();
        if (category == null) {
            throw new IllegalArgumentException("Select a category for " + type.name().toLowerCase(Locale.ROOT) + " rows.");
        }
        var date = CsvFiles.date(CsvFiles.value(row, map, "date"));
        var transaction = new LedgerService.Input(input.accountId(), category, Money.positive(amount.abs()), type,
                date, text(row, map, "description", 255, true), text(row, map, "merchant", 150, false),
                text(row, map, "notes", 1000, false));
        return new Row(number, State.READY, null, transaction, null, null, ledger.fingerprint(transaction));
    }

    private Row investment(Input input, CSVRecord row, int number, BrokerInstruments catalogue) {
        var map = input.mapping();
        if (map.get("status") != null && !map.get("status").isBlank()
                && !COMPLETED.contains(CsvFiles.value(row, map, "status").toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Select rows for completed trades only.");
        }
        var side = switch (CsvFiles.value(row, map, "type").toUpperCase(Locale.ROOT)) {
            case "BUY", "PURCHASE", "B", "LUMPSUM", "LUMP SUM", "ADDITIONAL PURCHASE" -> PortfolioMath.Side.BUY;
            case "SELL", "REDEEM", "REDEMPTION", "S" -> PortfolioMath.Side.SELL;
            case "SIP", "SIP PURCHASE" -> PortfolioMath.Side.SIP;
            case "DIVIDEND" -> PortfolioMath.Side.DIVIDEND;
            default -> throw new IllegalArgumentException("Use BUY, SELL, SIP or DIVIDEND.");
        };
        var units = CsvFiles.number(CsvFiles.value(row, map, "units"));
        var price = CsvFiles.number(CsvFiles.value(row, map, "price"));
        var fee = CsvFiles.value(row, map, "fees");
        var date = CsvFiles.date(CsvFiles.value(row, map, "date"));
        var instrument = BrokerInstruments.reference(input.source(), row, map);
        var resolved = catalogue.resolve(instrument);
        var execution = instrument.stockVenue() && !instrument.mightBeFund()
                ? InstrumentService.Exchange.valueOf(instrument.exchange()) : null;
        var investment = portfolio.normalize(new PortfolioService.Input(resolved.id(), side, units, price,
                fee.isBlank() ? Money.ZERO : CsvFiles.number(fee), date, instrument.stockIsin(), execution));
        var reference = CsvFiles.value(row, map, "externalId");
        return new Row(number, State.READY, null, null, investment, resolved.code(), tradeHash(input.source(), investment, reference),
                null, null, resolved.proposed(), resolved.proposed() == null ? null : reference);
    }

    private String tradeHash(Source source, PortfolioService.Input investment, String reference) {
        return reference == null || reference.isBlank() ? portfolio.fingerprint(investment)
                : Fingerprint.of(source, investment.instrumentId(), investment.date(), reference);
    }

    private String text(CSVRecord row, Map<String, String> mapping, String field, int limit, boolean required) {
        String value = CsvFiles.value(row, mapping, field);
        if (value.length() > limit || required && value.isBlank()) {
            throw new IllegalArgumentException("Check the " + field + " column (maximum " + limit + " characters).");
        }
        return value.isBlank() ? null : value;
    }

    private Map<CategoryService.Kind, Long> categories(Long income, Long expense) {
        var result = new LinkedHashMap<CategoryService.Kind, Long>();
        if (income != null) {
            result.put(CategoryService.Kind.INCOME, income);
        }
        if (expense != null) {
            result.put(CategoryService.Kind.EXPENSE, expense);
        }
        return result;
    }

    private Set<String> existing(long user, Source source, Set<String> hashes) {
        return source == Source.GENERIC ? ledger.existingHashes(user, hashes) : portfolio.existingHashes(user, hashes);
    }

    private Set<String> hashes(List<Row> rows) {
        return rows.stream().filter(row -> row.state() == State.READY && row.newInstrument() == null).map(Row::hash).collect(Collectors.toSet());
    }
}
