package com.kadambini.finance_tracker.common;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class UserWriteLock {
    private final JdbcClient db;

    UserWriteLock(JdbcClient db) {
        this.db = db;
    }

    public void acquire(long user) {
        db.sql("SELECT pg_advisory_xact_lock(:user)").param("user", user)
                .query((row, index) -> true).single();
    }
}
