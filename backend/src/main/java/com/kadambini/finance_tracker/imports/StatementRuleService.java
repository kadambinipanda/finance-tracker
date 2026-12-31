package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.accounts.AccountService;
import com.kadambini.finance_tracker.categories.CategoryService;
import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.UserWriteLock;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

@Service
public class StatementRuleService {
    record Input(@NotBlank @Size(max = 255) String matchText, @Positive Long accountId, @Positive Long categoryId,
                 @Positive Long sourceAccountId) {}
    record Rule(long id, String matchText, Long accountId, Long categoryId, Long sourceAccountId) {}

    private static final String COLUMNS = "id, match_text, account_id, category_id, source_account_id";
    private final JdbcClient db;
    private final AccountService accounts;
    private final CategoryService categories;
    private final UserWriteLock lock;

    StatementRuleService(JdbcClient db, AccountService accounts, CategoryService categories, UserWriteLock lock) {
        this.db = db;
        this.accounts = accounts;
        this.categories = categories;
        this.lock = lock;
    }

    List<Rule> list(long user) {
        return db.sql("SELECT " + COLUMNS + " FROM statement_rules WHERE user_id = :user ORDER BY match_text, id")
                .param("user", user).query(Rule.class).list();
    }

    @Transactional
    Rule create(long user, Input input) {
        lock.acquire(user);
        validateTarget(user, input);
        return db.sql("""
                INSERT INTO statement_rules (user_id, match_text, account_id, category_id, source_account_id)
                VALUES (:user, :text, :account, :category, :source)
                ON CONFLICT (user_id, match_text, account_id, category_id, source_account_id) DO UPDATE SET match_text = EXCLUDED.match_text
                RETURNING
                """ + COLUMNS).param("user", user).param("text", normalize(input.matchText()))
                .param("account", input.accountId()).param("category", input.categoryId()).param("source", input.sourceAccountId())
                .query(Rule.class).single();
    }

    @Transactional
    Rule update(long user, long id, Input input) {
        lock.acquire(user);
        validateTarget(user, input);
        try {
            return db.sql("""
                    UPDATE statement_rules SET match_text = :text, account_id = :account, category_id = :category, source_account_id = :source
                    WHERE user_id = :user AND id = :id RETURNING
                    """ + COLUMNS).param("user", user).param("id", id).param("text", normalize(input.matchText()))
                    .param("account", input.accountId()).param("category", input.categoryId()).param("source", input.sourceAccountId())
                    .query(Rule.class).optional()
                    .orElseThrow(() -> Api.missing("Statement rule"));
        } catch (DuplicateKeyException exception) {
            throw Api.conflict("That statement rule already exists.");
        }
    }

    @Transactional
    void delete(long user, long id) {
        lock.acquire(user);
        if (db.sql("DELETE FROM statement_rules WHERE user_id = :user AND id = :id")
                .param("user", user).param("id", id).update() == 0) {
            throw Api.missing("Statement rule");
        }
    }

    @Transactional
    int addExpenseStarters(long user) {
        lock.acquire(user);
        return db.sql("""
                INSERT INTO statement_rules (user_id, match_text, category_id)
                SELECT :user, starter.term, c.id
                FROM (VALUES ('restaurant', 'Dining out'), ('zomato', 'Dining out'), ('swiggy food', 'Dining out'),
                             ('grocery', 'Groceries'), ('instamart', 'Groceries'),
                             ('amazon marketplace', 'Shopping'), ('flipkart', 'Shopping'), ('myntra', 'Shopping'))
                    AS starter(term, category_name)
                JOIN categories c ON c.user_id IS NULL AND c.parent_id IS NULL
                    AND c.type = 'EXPENSE' AND c.name = starter.category_name
                WHERE NOT EXISTS (SELECT 1 FROM statement_rules r JOIN categories target ON target.id = r.category_id
                    WHERE r.user_id = :user AND r.match_text = starter.term AND r.source_account_id IS NULL
                        AND target.type IN ('EXPENSE', 'SAVINGS'))
                ON CONFLICT (user_id, match_text, account_id, category_id, source_account_id) DO NOTHING
                """).param("user", user).update();
    }

    @Transactional
    public void rememberTransfer(long user, long account, String matchText) {
        create(user, new Input(matchText, account, null, null));
    }

    private void validateTarget(long user, Input input) {
        if ((input.accountId() == null) == (input.categoryId() == null)) {
            throw Api.invalid("Choose either an account or a category for this rule.");
        }
        if (input.sourceAccountId() != null && input.sourceAccountId().equals(input.accountId())) {
            throw Api.invalid("A transfer rule needs two different accounts.");
        }
        var ids = java.util.stream.Stream.of(input.accountId(), input.sourceAccountId()).filter(java.util.Objects::nonNull).toList();
        if (accounts.byIds(user, ids).size() != ids.size()) throw Api.missing("Account");
        if (input.categoryId() != null) categories.require(user, input.categoryId());
    }

    private String normalize(String text) {
        var normalized = text == null ? "" : text.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (normalized.length() < 4 || normalized.length() > 255 || normalized.matches("[0-9]{1,7}")) {
            throw Api.invalid("Enter at least four characters of recognizable statement text, such as a merchant name or account reference.");
        }
        return normalized;
    }
}
