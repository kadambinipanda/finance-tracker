package com.kadambini.finance_tracker.auth;

import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.UserWriteLock;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

@Service
class WorkspaceService {
    private static final List<String> OWNED_TABLES = List.of("goal_allocations", "goals", "budgets", "statement_rules",
            "transaction_audit", "transactions", "investment_transactions", "manual_stock_prices", "target_allocations",
            "import_previews", "import_batches", "import_templates", "accounts", "categories");
    private final JdbcClient db;
    private final JsonMapper json;
    private final UserRepository users;
    private final PasswordEncoder passwords;
    private final UserWriteLock lock;

    WorkspaceService(JdbcClient db, JsonMapper json, UserRepository users, PasswordEncoder passwords, UserWriteLock lock) {
        this.db = db;
        this.json = json;
        this.users = users;
        this.passwords = passwords;
        this.lock = lock;
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public JsonNode export(long user) {
        var owner = users.findById(user).orElseThrow(() -> Api.missing("User"));
        var result = json.createObjectNode().put("formatVersion", 1).put("email", owner.getEmail()).put("exportedAt", Instant.now().toString());
        for (var table : OWNED_TABLES) {
            var data = db.sql("SELECT COALESCE(jsonb_agg(to_jsonb(t) - 'user_id'), '[]')::text FROM " + table + " t WHERE user_id = :user")
                    .param("user", user).query(String.class).single();
            result.set(table, json.readTree(data));
        }
        result.set("instruments", json.readTree(db.sql("""
                SELECT COALESCE(jsonb_agg(to_jsonb(i)), '[]')::text FROM instruments i WHERE i.id IN (
                  SELECT instrument_id FROM investment_transactions WHERE user_id = :user
                  UNION SELECT instrument_id FROM manual_stock_prices WHERE user_id = :user
                  UNION SELECT instrument_id FROM goal_allocations WHERE user_id = :user
                )
                """).param("user", user).query(String.class).single()));
        return result;
    }

    @Transactional
    public void delete(long user, WorkspaceController.Deletion input) {
        lock.acquire(user);
        var owner = users.findById(user).orElseThrow(() -> Api.missing("User"));
        if (!"DELETE".equals(input.confirmation()) || input.password().getBytes(StandardCharsets.UTF_8).length > 72
                || !passwords.matches(input.password(), owner.getPasswordHash())) {
            throw Api.invalid("Enter your password and type DELETE to remove your workspace.");
        }
        db.sql("SELECT id FROM users WHERE id = :user FOR UPDATE").param("user", user).query(Long.class).single();
        for (var table : OWNED_TABLES) db.sql("DELETE FROM " + table + " WHERE user_id = :user").param("user", user).update();
        db.sql("DELETE FROM users WHERE id = :user").param("user", user).update();
    }
}
