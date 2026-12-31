package com.kadambini.finance_tracker.transactions;

import com.fasterxml.jackson.annotation.JsonProperty;

import com.kadambini.finance_tracker.accounts.AccountService;
import com.kadambini.finance_tracker.categories.CategoryService;
import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Fingerprint;
import com.kadambini.finance_tracker.common.Money;
import com.kadambini.finance_tracker.common.UserWriteLock;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class LedgerService {
    public enum Type { INCOME, EXPENSE, SAVINGS, TRANSFER_OUT, TRANSFER_IN }

    public record Input(@NotNull Long accountId, @NotNull Long categoryId, @NotNull BigDecimal amount,
                        @NotNull CategoryService.Kind type, @NotNull LocalDate date,
                        @NotBlank @Size(max = 255) String description, @Size(max = 150) String merchant,
                        @Size(max = 1000) String notes) {}

    public record Transfer(@NotNull Long fromAccountId, @NotNull Long toAccountId, @NotNull BigDecimal amount,
                           @NotNull LocalDate date, @NotBlank @Size(max = 255) String description,
                           @Size(max = 1000) String notes) {}

    public record StatementTransfer(long statementAccount, Transfer transfer, String hash, String reference) {
        public TransferKey key() {
            boolean outgoing = statementAccount == transfer.fromAccountId();
            return new TransferKey(transfer.date(), transfer.amount(), outgoing ? transfer.toAccountId() : transfer.fromAccountId(),
                    outgoing ? Type.TRANSFER_OUT : Type.TRANSFER_IN);
        }
    }

    public record TransferKey(LocalDate date, BigDecimal amount, long otherAccount, Type direction) {}

    public record StatementLeg(long id, LocalDate date, BigDecimal amount, long otherAccount, Type direction,
                               String hash, String reference) {
        public TransferKey key() {
            return new TransferKey(date, amount, otherAccount, direction);
        }
    }

    public record Entry(long id, long accountId, Long categoryId, BigDecimal amount, Type type,
                        LocalDate date, String description, String merchant, String notes, UUID transferGroup) {}

    public record CategoryAmount(CategoryService.Kind type, long categoryId, BigDecimal amount) {}
    public record RecurringExpense(String label, BigDecimal typicalAmount, LocalDate lastDate, int occurrences) {}
    public record Trend(LocalDate month, BigDecimal income, BigDecimal expense, BigDecimal savingsContributions) {
        @JsonProperty
        public BigDecimal netSavings() {
            return income.subtract(expense);
        }
    }

    static final String COLUMNS = """
            id, account_id, category_id, amount, type, txn_date AS date, description, merchant, notes, transfer_group
            """;
    private static final String DELTA = """
            SUM(CASE WHEN type IN ('INCOME', 'TRANSFER_IN') THEN amount ELSE -amount END)
            """;
    private static final String MONTHLY_CASH_FLOW = """
            SELECT date_trunc('month', txn_date)::date AS month,
                COALESCE(SUM(amount) FILTER (WHERE type = 'INCOME'), 0) AS income,
                COALESCE(SUM(amount) FILTER (WHERE type = 'EXPENSE'), 0) AS expense,
                COALESCE(SUM(amount) FILTER (WHERE type = 'SAVINGS'), 0) AS savings_contributions
            FROM transactions
            WHERE user_id = :user AND type IN ('INCOME', 'EXPENSE', 'SAVINGS')
            """;

    private final JdbcClient db;
    private final AccountService accounts;
    private final CategoryService categories;
    private final UserWriteLock lock;

    LedgerService(JdbcClient db, AccountService accounts, CategoryService categories, UserWriteLock lock) {
        this.db = db;
        this.accounts = accounts;
        this.categories = categories;
        this.lock = lock;
    }

    public Map<Long, BigDecimal> deltas(long user, Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return db.sql("SELECT account_id, " + DELTA + """
                AS delta FROM transactions WHERE user_id = :user AND account_id IN (:ids) GROUP BY account_id
                """).param("user", user).param("ids", ids)
                .query((row, index) -> Map.entry(row.getLong("account_id"), row.getBigDecimal("delta")))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public BigDecimal totalDelta(long user) {
        return db.sql("SELECT COALESCE(" + DELTA + ", 0) FROM transactions WHERE user_id = :user")
                .param("user", user).query(BigDecimal.class).single();
    }

    public List<CategoryAmount> expenses(long user, LocalDate start, LocalDate end) {
        return categoryAmounts(user, start, end, List.of(CategoryService.Kind.EXPENSE));
    }

    public List<CategoryAmount> categoryAmounts(long user, LocalDate start, LocalDate end, List<CategoryService.Kind> types) {
        return db.sql("""
                SELECT type, category_id, SUM(amount) AS amount FROM transactions
                WHERE user_id = :user AND type IN (:types) AND txn_date >= :start AND txn_date < :end
                GROUP BY type, category_id ORDER BY amount DESC, category_id
                """).param("user", user).param("types", types.stream().map(Enum::name).toList())
                .param("start", start).param("end", end).query(CategoryAmount.class).list();
    }

    public List<RecurringExpense> recurringExpenses(long user, LocalDate end) {
        return db.sql("""
                WITH expenses AS (
                    SELECT id, account_id, txn_date, amount,
                        trim(lower(regexp_replace(regexp_replace(coalesce(nullif(merchant, ''), description),
                            '[0-9a-f]{12,}|[0-9]{5,}', ' ', 'gi'), '[^[:alnum:]]+', ' ', 'g'))) AS label
                    FROM transactions WHERE user_id = :user AND type = 'EXPENSE' AND txn_date >= :start AND txn_date < :end
                ), gaps AS (
                    SELECT *, txn_date - lag(txn_date) OVER (PARTITION BY account_id, label ORDER BY txn_date, id) AS days
                    FROM expenses WHERE length(label) >= 4
                )
                SELECT label, round(avg(amount), 2) AS typical_amount, max(txn_date) AS last_date, count(*) AS occurrences
                FROM gaps GROUP BY account_id, label
                HAVING count(*) >= 3 AND count(DISTINCT date_trunc('month', txn_date)) = count(*)
                    AND min(days) >= 20 AND max(days) <= 42 AND max(amount) - min(amount) <= avg(amount) * 0.10
                    AND max(txn_date) >= :recent
                ORDER BY typical_amount DESC, label LIMIT 12
                """).param("user", user).param("start", end.minusMonths(6)).param("end", end)
                .param("recent", end.minusDays(62)).query(RecurringExpense.class).list();
    }

    public List<Trend> trend(long user, LocalDate start, LocalDate end) {
        return db.sql(MONTHLY_CASH_FLOW + """
                AND txn_date >= :start AND txn_date < :end
                GROUP BY 1 ORDER BY 1
                """).param("user", user).param("start", start).param("end", end).query(Trend.class).list();
    }

    public List<Trend> recentRecordedMonths(long user, LocalDate end, int limit) {
        return db.sql(MONTHLY_CASH_FLOW + """
                AND txn_date < :end
                GROUP BY 1
                HAVING COUNT(*) FILTER (WHERE type = 'INCOME') > 0 AND COUNT(*) FILTER (WHERE type = 'EXPENSE') > 0
                ORDER BY 1 DESC LIMIT :limit
                """).param("user", user).param("end", end).param("limit", limit).query(Trend.class).list();
    }

    Api.Page<Entry> list(long user, LocalDate from, LocalDate to, Long account, Long category, Type type,
                        String search, int page, int size) {
        var offset = Api.Page.offset(page, size);
        if (from != null && to != null && from.isAfter(to)) {
            throw Api.invalid("The starting date must be on or before the end date.");
        }
        if (account != null) {
            accounts.require(user, account);
        }
        if (category != null) {
            categories.require(user, category);
        }
        var where = new StringBuilder(" FROM transactions WHERE user_id = :user");
        var parameters = new LinkedHashMap<String, Object>();
        parameters.put("user", user);
        filter(where, parameters, "fromDate", "txn_date >= :fromDate", from);
        filter(where, parameters, "toDate", "txn_date <= :toDate", to);
        filter(where, parameters, "account", "account_id = :account", account);
        filter(where, parameters, "category", "category_id = :category", category);
        filter(where, parameters, "type", "type = :type", type == null ? null : type.name());
        filter(where, parameters, "search", """
                strpos(lower(concat_ws(' ', description, merchant, notes)), :search) > 0
                """, search == null || search.isBlank() ? null : search.strip().toLowerCase(Locale.ROOT));
        long total = db.sql("SELECT COUNT(*)" + where).params(parameters).query(Long.class).single();
        var entries = db.sql("SELECT " + COLUMNS + where + " ORDER BY txn_date DESC, id DESC LIMIT :size OFFSET :offset")
                .params(parameters).param("size", size).param("offset", offset).query(Entry.class).list();
        return new Api.Page<>(entries, page, size, total);
    }

    private void filter(StringBuilder where, Map<String, Object> parameters, String key, String clause, Object value) {
        if (value != null) {
            where.append(" AND ").append(clause);
            parameters.put(key, value);
        }
    }

    Entry read(long user, long id) {
        return db.sql("SELECT " + COLUMNS + " FROM transactions WHERE user_id = :user AND id = :id")
                .param("user", user).param("id", id).query(Entry.class).optional()
                .orElseThrow(() -> Api.missing("Transaction"));
    }

    @Transactional
    public Entry add(long user, Input input) {
        lock.acquire(user);
        validateImportReferences(user, input.accountId(), Map.of(input.type(), input.categoryId()));
        return insertCash(user, input, null);
    }

    public void validateImportReferences(long user, long account, Map<CategoryService.Kind, Long> ids) {
        accounts.require(user, account);
        var available = categories.byIds(user, ids.values());
        ids.forEach((kind, id) -> validateCategory(available, id, kind));
    }

    public void validateStatementReferences(long user, Set<Long> accountIds, List<Input> cash) {
        if (accounts.byIds(user, accountIds).size() != accountIds.size()) {
            throw Api.missing("Account");
        }
        var available = categories.byIds(user, cash.stream().map(Input::categoryId).distinct().toList());
        cash.forEach(input -> validateCategory(available, input.categoryId(), input.type()));
    }

    private void validateCategory(Map<Long, CategoryService.Item> available, long id, CategoryService.Kind kind) {
        var category = available.get(id);
        if (category == null) {
            throw Api.missing("Category");
        }
        if (category.type() != kind) {
            throw Api.invalid("Category and transaction types must match.");
        }
    }

    public Entry insertCash(long user, Input input, Long batch) {
        return insertCash(user, input, batch, fingerprint(input));
    }

    public Entry insertCash(long user, Input input, Long batch, String hash) {
        return insert(user, input.accountId(), input.categoryId(), Money.positive(input.amount()),
                Type.valueOf(input.type().name()), input.date(), input.description().strip(),
                input.merchant(), input.notes(), null, hash, batch, null);
    }

    public String fingerprint(Input input) {
        var direction = input.type() == CategoryService.Kind.SAVINGS ? CategoryService.Kind.EXPENSE : input.type();
        return Fingerprint.of(input.accountId(), input.date(), direction,
                Money.positive(input.amount()).toPlainString(),
                input.description().strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " "));
    }

    public Set<String> existingHashes(long user, Collection<String> hashes) {
        if (hashes.isEmpty()) {
            return Set.of();
        }
        return db.sql("""
                SELECT DISTINCT dedupe_hash FROM transactions WHERE user_id = :user AND dedupe_hash IN (:hashes)
                """).param("user", user).param("hashes", hashes).query(String.class).set();
    }

    @Transactional
    public Entry update(long user, long id, Input input) {
        lock.acquire(user);
        var before = read(user, id);
        if (before.transferGroup() != null) {
            throw Api.invalid("Edit this entry through its linked transfer.");
        }
        validateImportReferences(user, input.accountId(), Map.of(input.type(), input.categoryId()));
        var hash = fingerprint(input);
        var original = new Input(before.accountId(), before.categoryId(), before.amount(), CategoryService.Kind.valueOf(before.type().name()),
                before.date(), before.description(), before.merchant(), before.notes());
        audit(user, "id = :key", id, "UPDATE");
        return db.sql("""
                UPDATE transactions SET account_id = :account, category_id = :category, amount = :amount,
                    type = :type, txn_date = :date, description = :description, merchant = :merchant,
                    notes = :notes, dedupe_hash = CASE WHEN :sameIdentity THEN COALESCE(dedupe_hash, :hash) ELSE :hash END
                WHERE user_id = :user AND id = :id RETURNING
                """ + COLUMNS).param("user", user).param("id", id).param("account", input.accountId())
                .param("category", input.categoryId()).param("amount", Money.positive(input.amount()))
                .param("type", input.type().name()).param("date", input.date())
                .param("description", input.description().strip()).param("merchant", input.merchant())
                .param("notes", input.notes()).param("hash", hash).param("sameIdentity", hash.equals(fingerprint(original)))
                .query(Entry.class).single();
    }

    @Transactional
    public List<Entry> createTransfer(long user, Transfer transfer) {
        lock.acquire(user);
        validateTransfer(user, transfer);
        return insertTransfer(user, transfer, null, null);
    }

    public void insertStatementTransfer(long user, StatementTransfer statement, long batch) {
        insertTransfer(user, statement.transfer(), statement, batch);
    }

    void reclassify(long user, Entry entry, long otherAccount, Entry counterpart, String reference) {
        var group = UUID.randomUUID();
        var ownType = entry.type() == Type.EXPENSE ? Type.TRANSFER_OUT : Type.TRANSFER_IN;
        var otherType = ownType == Type.TRANSFER_OUT ? Type.TRANSFER_IN : Type.TRANSFER_OUT;
        convertEntry(user, entry, ownType, group, reference);
        if (counterpart != null) {
            convertEntry(user, counterpart, otherType, group, reference);
        } else {
            insert(user, otherAccount, null, entry.amount(), otherType, entry.date(), entry.description(), null,
                    entry.notes(), group, null, null, reference);
        }
    }

    private void convertEntry(long user, Entry entry, Type newType, UUID group, String reference) {
        if (audit(user, "id = :key", entry.id(), "UPDATE") != 1 || db.sql("""
                UPDATE transactions SET type = :newType, category_id = NULL, transfer_group = :group,
                    statement_reference = COALESCE(:reference, statement_reference)
                WHERE user_id = :user AND id = :id AND type = :oldType AND transfer_group IS NULL
                """).param("user", user).param("id", entry.id()).param("oldType", entry.type().name())
                .param("newType", newType.name()).param("group", group).param("reference", reference).update() != 1) {
            throw Api.conflict("A transaction changed. Preview the reclassification again.");
        }
    }

    private List<Entry> insertTransfer(long user, Transfer transfer, StatementTransfer statement, Long batch) {
        var group = UUID.randomUUID();
        var amount = Money.positive(transfer.amount());
        Long statementAccount = statement == null ? null : statement.statementAccount();
        var outgoingHash = transfer.fromAccountId().equals(statementAccount) ? statement.hash() : null;
        var incomingHash = transfer.toAccountId().equals(statementAccount) ? statement.hash() : null;
        var reference = statement == null ? null : statement.reference();
        return List.of(
                insert(user, transfer.fromAccountId(), null, amount, Type.TRANSFER_OUT, transfer.date(),
                        transfer.description().strip(), null, transfer.notes(), group, outgoingHash, batch, reference),
                insert(user, transfer.toAccountId(), null, amount, Type.TRANSFER_IN, transfer.date(),
                        transfer.description().strip(), null, transfer.notes(), group, incomingHash, batch, reference));
    }

    public List<StatementLeg> statementLegs(long user, long account, List<StatementTransfer> transfers) {
        if (transfers.isEmpty()) {
            return List.of();
        }
        var keys = transfers.stream().map(StatementTransfer::key).distinct().toList();
        var parameters = new LinkedHashMap<String, Object>();
        var tuples = new java.util.StringJoiner(", ");
        for (int index = 0; index < keys.size(); index++) {
            var key = keys.get(index);
            var suffix = Integer.toString(index);
            tuples.add("(:date" + suffix + ", :amount" + suffix + ", :other" + suffix + ", :direction" + suffix + ")");
            parameters.put("date" + suffix, key.date());
            parameters.put("amount" + suffix, key.amount());
            parameters.put("other" + suffix, key.otherAccount());
            parameters.put("direction" + suffix, key.direction().name());
        }
        var references = transfers.stream().map(StatementTransfer::reference).filter(java.util.Objects::nonNull).distinct().toList();
        var referenceFilter = references.isEmpty() ? "" : " OR own.statement_reference IN (:references)";
        if (!references.isEmpty()) {
            parameters.put("references", references);
        }
        return db.sql("""
                SELECT own.id, own.txn_date AS date, own.amount, other.account_id AS other_account,
                    own.type AS direction, own.dedupe_hash AS hash, own.statement_reference AS reference
                FROM transactions own JOIN transactions other
                    ON own.user_id = other.user_id AND own.transfer_group = other.transfer_group AND own.id <> other.id
                WHERE own.user_id = :user AND own.account_id = :account
                    AND ((own.txn_date, own.amount, other.account_id, own.type) IN (
                """ + tuples + ")" + referenceFilter + ")")
                .param("user", user).param("account", account).params(parameters).query(StatementLeg.class).list();
    }

    public void recordStatementLeg(long user, long batch, StatementLeg leg, StatementTransfer statement) {
        db.sql("""
                UPDATE transactions SET dedupe_hash = :hash, import_batch_id = COALESCE(import_batch_id, :batch),
                    statement_reference = COALESCE(statement_reference, :reference)
                WHERE user_id = :user AND id = :id AND dedupe_hash IS NULL
                """).param("user", user).param("id", leg.id()).param("batch", batch)
                .param("hash", statement.hash()).param("reference", statement.reference()).update();
    }

    List<Entry> transfer(long user, UUID group) {
        var entries = db.sql("SELECT " + COLUMNS + " FROM transactions WHERE user_id = :user AND transfer_group = :group")
                .param("user", user).param("group", group).query(Entry.class).list();
        if (entries.isEmpty()) {
            throw Api.missing("Transfer");
        }
        return entries;
    }
    @Transactional
    public List<Entry> updateTransfer(long user, UUID group, Transfer transfer) {
        lock.acquire(user);
        validateTransfer(user, transfer);
        if (audit(user, "transfer_group = :key", group, "UPDATE") != 2) {
            throw Api.missing("Transfer");
        }
        return db.sql("""
                UPDATE transactions SET account_id = CASE WHEN type = 'TRANSFER_OUT' THEN :source ELSE :destination END,
                    amount = :amount, txn_date = :date, description = :description, notes = :notes
                WHERE user_id = :user AND transfer_group = :group RETURNING
                """ + COLUMNS).param("source", transfer.fromAccountId()).param("destination", transfer.toAccountId())
                .param("amount", Money.positive(transfer.amount())).param("date", transfer.date())
                .param("description", transfer.description().strip()).param("notes", transfer.notes())
                .param("user", user).param("group", group).query(Entry.class).list();
    }

    @Transactional
    public void delete(long user, long id) {
        lock.acquire(user);
        var entry = read(user, id);
        if (entry.transferGroup() == null) {
            deleteEntries(user, "id = :key", id);
        } else {
            deleteEntries(user, "transfer_group = :key", entry.transferGroup());
        }
    }

    private void validateTransfer(long user, Transfer transfer) {
        if (transfer.fromAccountId().equals(transfer.toAccountId())) {
            throw Api.invalid("Select two different accounts.");
        }
        if (accounts.byIds(user, List.of(transfer.fromAccountId(), transfer.toAccountId())).size() != 2) {
            throw Api.missing("Account");
        }
    }

    private Entry insert(long user, long account, Long category, BigDecimal amount, Type type, LocalDate date,
                         String description, String merchant, String notes, UUID group, String hash, Long batch,
                         String statementReference) {
        return db.sql("""
                INSERT INTO transactions (user_id, account_id, category_id, amount, type, txn_date,
                    description, merchant, notes, transfer_group, dedupe_hash, import_batch_id, statement_reference)
                VALUES (:user, :account, :category, :amount, :type, :date, :description, :merchant, :notes,
                    :group, :hash, :batch, :statementReference) RETURNING
                """ + COLUMNS).param("user", user).param("account", account).param("category", category)
                .param("amount", amount).param("type", type.name()).param("date", date)
                .param("description", description).param("merchant", merchant).param("notes", notes)
                .param("group", group).param("hash", hash).param("batch", batch)
                .param("statementReference", statementReference).query(Entry.class).single();
    }

    private int audit(long user, String locator, Object key, String operation) {
        return db.sql("""
                INSERT INTO transaction_audit (user_id, transaction_id, operation, before_state)
                SELECT user_id, id, :operation, to_jsonb(t) FROM transactions t WHERE user_id = :user AND
                """ + locator).param("user", user).param("key", key).param("operation", operation).update();
    }

    private void deleteEntries(long user, String locator, Object key) {
        audit(user, locator, key, "DELETE");
        db.sql("DELETE FROM transactions WHERE user_id = :user AND " + locator)
                .param("user", user).param("key", key).update();
    }
}
