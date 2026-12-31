package com.kadambini.finance_tracker.accounts;

import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Money;
import com.kadambini.finance_tracker.common.UserWriteLock;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class AccountService {
    public enum Type { BANK, CASH, CREDIT_CARD, WALLET }

    public record Input(@NotBlank @Size(max = 100) String name, @NotNull Type type, @NotNull BigDecimal openingBalance,
                        List<@NotBlank @Size(max = 255) String> upiIds,
                        List<@NotBlank @Size(max = 255) String> accountNumbers) {}

    public record Account(long id, String name, Type type, BigDecimal openingBalance, String currency,
                          List<String> upiIds, List<String> accountNumbers) {}

    private static final String COLUMNS = "id, name, type, opening_balance, currency, upi_ids, account_numbers";
    private static final Pattern UPI_ID = Pattern.compile("[a-z0-9._-]+@[a-z0-9._-]+");
    private static final Pattern ACCOUNT_NUMBER = Pattern.compile("[0-9]{8,}|[0-9]*[x*•]+[ -]?[0-9]{4,}");
    private static final RowMapper<Account> ACCOUNT = (row, number) -> new Account(row.getLong("id"),
            row.getString("name"), Type.valueOf(row.getString("type")), row.getBigDecimal("opening_balance"),
            row.getString("currency"), List.of((String[]) row.getArray("upi_ids").getArray()),
            List.of((String[]) row.getArray("account_numbers").getArray()));

    private final JdbcClient db;
    private final UserWriteLock lock;

    AccountService(JdbcClient db, UserWriteLock lock) {
        this.db = db;
        this.lock = lock;
    }

    public Account require(long user, long id) {
        return db.sql("""
                SELECT %s FROM accounts
                WHERE user_id = :user AND id = :id
                """.formatted(COLUMNS)).param("user", user).param("id", id).query(ACCOUNT).optional()
                .orElseThrow(() -> Api.missing("Account"));
    }

    public Map<Long, Account> byIds(long user, Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return db.sql("""
                SELECT %s FROM accounts
                WHERE user_id = :user AND id IN (:ids)
                """.formatted(COLUMNS)).param("user", user).param("ids", ids).query(ACCOUNT).list().stream()
                .collect(Collectors.toMap(Account::id, account -> account));
    }

    public BigDecimal openingTotal(long user) {
        return db.sql("SELECT COALESCE(SUM(opening_balance), 0) FROM accounts WHERE user_id = :user")
                .param("user", user).query(BigDecimal.class).single();
    }

    Api.Page<Account> list(long user, int page, int size) {
        int offset = Api.Page.offset(page, size);
        var accounts = db.sql("""
                SELECT %s FROM accounts
                WHERE user_id = :user ORDER BY name, id LIMIT :size OFFSET :offset
                """.formatted(COLUMNS)).param("user", user).param("size", size).param("offset", offset).query(ACCOUNT).list();
        long total = db.sql("SELECT COUNT(*) FROM accounts WHERE user_id = :user").param("user", user)
                .query(Long.class).single();
        return new Api.Page<>(accounts, page, size, total);
    }

    Account create(long user, Input input) {
        try {
            return db.sql("""
                    INSERT INTO accounts (user_id, name, type, opening_balance, upi_ids, account_numbers)
                    VALUES (:user, :name, :type, :amount, COALESCE(:upiIds, ARRAY[]::text[]),
                        COALESCE(:accountNumbers, ARRAY[]::text[])) RETURNING %s
                    """.formatted(COLUMNS)).param("user", user).param("name", input.name().strip()).param("type", input.type().name())
                    .param("amount", Money.signed(input.openingBalance())).param("upiIds", upiIds(input.upiIds()))
                    .param("accountNumbers", accountNumbers(input.accountNumbers())).query(ACCOUNT).single();
        } catch (DuplicateKeyException exception) {
            throw Api.conflict("An account already uses this name.");
        }
    }

    Account update(long user, long id, Input input) {
        try {
            return db.sql("""
                    UPDATE accounts SET name = :name, type = :type, opening_balance = :amount,
                        upi_ids = COALESCE(:upiIds, upi_ids), account_numbers = COALESCE(:accountNumbers, account_numbers)
                    WHERE user_id = :user AND id = :id RETURNING %s
                    """.formatted(COLUMNS)).param("user", user).param("id", id).param("name", input.name().strip())
                    .param("type", input.type().name()).param("amount", Money.signed(input.openingBalance()))
                    .param("upiIds", upiIds(input.upiIds())).param("accountNumbers", accountNumbers(input.accountNumbers()))
                    .query(ACCOUNT).optional().orElseThrow(() -> Api.missing("Account"));
        } catch (DuplicateKeyException exception) {
            throw Api.conflict("An account already uses this name.");
        }
    }

    private static SqlArrayValue upiIds(List<String> values) {
        return identifiers(values, UPI_ID, "Enter complete UPI IDs such as name@bank, one per line.");
    }

    private static SqlArrayValue accountNumbers(List<String> values) {
        return identifiers(values, ACCOUNT_NUMBER,
                "Enter the full account number or a masked version such as XXXX1234, one per line.");
    }

    private static SqlArrayValue identifiers(List<String> values, Pattern pattern, String error) {
        if (values == null) {
            return null;
        }
        var ids = values.stream().map(value -> value.strip().toLowerCase(Locale.ROOT)).distinct().toList();
        if (ids.stream().anyMatch(id -> !pattern.matcher(id).matches())) {
            throw Api.invalid(error);
        }
        return new SqlArrayValue("text", ids.toArray());
    }

    @Transactional
    public void delete(long user, long id) {
        lock.acquire(user);
        try {
            if (db.sql("DELETE FROM accounts WHERE user_id = :user AND id = :id")
                    .param("user", user).param("id", id).update() == 0) {
                throw Api.missing("Account");
            }
        } catch (DataIntegrityViolationException exception) {
            throw Api.conflict("This account is linked to transactions or goals.");
        }
    }
}
