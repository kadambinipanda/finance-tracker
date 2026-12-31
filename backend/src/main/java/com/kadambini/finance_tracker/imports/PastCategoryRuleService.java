package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.categories.CategoryService.Kind;
import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Fingerprint;
import com.kadambini.finance_tracker.common.UserWriteLock;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@Service
class PastCategoryRuleService {
    private static final int MAX_ROWS = 5000;

    record Entry(long id, long accountId, LocalDate date, String description, BigDecimal amount,
                 long currentCategoryId, Long suggestedCategoryId, String suggestedType, boolean defaultCategory) {}
    record Suggestion(Entry expense, String version) {}
    record Preview(List<Suggestion> rows, boolean hasMore) {}
    record Selection(@Positive long id, @NotBlank String version) {}
    record Apply(Boolean includeCategorized, @NotEmpty @Size(max = MAX_ROWS) List<@Valid @NotNull Selection> selections) {}
    record Result(int updated) {}
    private record Change(long id, long currentCategoryId, long suggestedCategoryId, String suggestedType) {}

    private final JdbcClient db;
    private final JsonMapper json;
    private final UserWriteLock lock;

    PastCategoryRuleService(JdbcClient db, JsonMapper json, UserWriteLock lock) {
        this.db = db;
        this.json = json;
        this.lock = lock;
    }

    Preview preview(long user, Kind type, boolean includeCategorized) {
        var matches = matches(user, type, includeCategorized, List.of(), MAX_ROWS + 1);
        var rows = matches.stream().limit(MAX_ROWS).map(entry -> new Suggestion(entry,
                entry.suggestedCategoryId() == null ? null : Fingerprint.of(entry))).toList();
        return new Preview(rows, matches.size() > MAX_ROWS);
    }

    private List<Entry> matches(long user, Kind type, boolean includeCategorized, List<Long> ids, int limit) {
        var defaultCategory = type == Kind.INCOME ? "Other income" : "Other expenses";
        var targetTypes = type == Kind.INCOME ? List.of("INCOME") : List.of("EXPENSE", "SAVINGS");
        var idsFilter = ids.isEmpty() ? "" : " AND t.id IN (:ids)";
        var statement = db.sql("""
                SELECT t.id, t.account_id, t.txn_date AS date, t.description, t.amount, t.category_id AS current_category_id,
                    CASE WHEN count(DISTINCT r.category_id) = 1 THEN min(r.category_id) END AS suggested_category_id,
                    CASE WHEN count(DISTINCT r.category_id) = 1 THEN min(target.type) END AS suggested_type,
                    (c.user_id IS NULL AND c.parent_id IS NULL AND c.name = :defaultCategory) AS default_category
                FROM transactions t JOIN categories c ON c.id = t.category_id
                JOIN statement_rules r ON r.user_id = t.user_id AND r.category_id IS NOT NULL
                    AND (r.source_account_id IS NULL OR r.source_account_id = t.account_id)
                    AND strpos(lower(regexp_replace(t.description, '[[:space:]]+', ' ', 'g')), r.match_text) > 0
                JOIN categories target ON target.id = r.category_id AND target.type IN (:targetTypes)
                    AND (target.user_id IS NULL OR target.user_id = t.user_id)
                WHERE t.user_id = :user AND t.import_batch_id IS NOT NULL AND t.type = :type
                    AND (:includeCategorized OR (c.user_id IS NULL AND c.parent_id IS NULL AND c.name = :defaultCategory))
                """ + idsFilter + """

                GROUP BY t.id, c.id
                HAVING count(DISTINCT r.category_id) > 1 OR min(r.category_id) <> t.category_id
                ORDER BY (count(DISTINCT r.category_id) = 1) DESC, t.txn_date DESC, t.id DESC LIMIT :limit
                """).param("user", user).param("type", type.name()).param("targetTypes", targetTypes)
                .param("defaultCategory", defaultCategory).param("includeCategorized", includeCategorized).param("limit", limit);
        if (!ids.isEmpty()) statement.param("ids", ids);
        return statement.query(Entry.class).list();
    }

    @Transactional
    public Result apply(long user, Kind type, Apply input) {
        lock.acquire(user);
        var ids = input.selections().stream().map(Selection::id).distinct().toList();
        if (ids.size() != input.selections().size()) {
            throw Api.invalid("Select each transaction once.");
        }
        var matches = matches(user, type, Boolean.TRUE.equals(input.includeCategorized()), ids, ids.size()).stream()
                .collect(Collectors.toMap(Entry::id, entry -> entry));
        var changes = new ArrayList<Change>();
        for (var selection : input.selections()) {
            var entry = matches.get(selection.id());
            if (entry == null || entry.suggestedCategoryId() == null || !selection.version().equals(Fingerprint.of(entry))) {
                throw Api.conflict("A rule or transaction changed. Preview the rules again.");
            }
            changes.add(new Change(entry.id(), entry.currentCategoryId(), entry.suggestedCategoryId(), entry.suggestedType()));
        }

        int updated = db.sql("""
                WITH changes AS (
                    SELECT * FROM jsonb_to_recordset(CAST(:changes AS jsonb))
                        AS change(id bigint, "currentCategoryId" bigint, "suggestedCategoryId" bigint, "suggestedType" text)
                ), audited AS (
                    INSERT INTO transaction_audit (user_id, transaction_id, operation, before_state)
                    SELECT t.user_id, t.id, 'UPDATE', to_jsonb(t)
                    FROM transactions t JOIN changes c ON t.id = c.id AND t.category_id = c."currentCategoryId"
                    WHERE t.user_id = :user AND t.type = :type AND t.import_batch_id IS NOT NULL
                    RETURNING transaction_id
                ), updated AS (
                    UPDATE transactions t SET category_id = c."suggestedCategoryId", type = c."suggestedType"
                    FROM changes c JOIN audited a ON a.transaction_id = c.id
                    WHERE t.user_id = :user AND t.id = c.id AND t.category_id = c."currentCategoryId"
                    RETURNING t.id
                ) SELECT count(*) FROM updated
                """).param("user", user).param("type", type.name()).param("changes", json.writeValueAsString(changes)).query(Integer.class).single();
        if (updated != changes.size()) {
            throw Api.conflict("A transaction changed. Preview the rules again.");
        }
        return new Result(updated);
    }
}
