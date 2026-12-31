package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.portfolio.PriceProvider.Quote;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;

@Repository
class PriceHistory {
    private final JdbcClient db;
    private final JdbcTemplate batches;

    PriceHistory(JdbcClient db, JdbcTemplate batches) {
        this.db = db;
        this.batches = batches;
    }

    List<Quote> latest(List<Long> ids, LocalDate asOf) {
        return db.sql("""
                SELECT DISTINCT ON (instrument_id) instrument_id, price_date AS date, price
                FROM price_history WHERE instrument_id IN (:ids) AND price_date <= :asOf
                ORDER BY instrument_id, price_date DESC
                """).param("ids", ids).param("asOf", asOf).query(Quote.class).list();
    }

    void save(List<Quote> quotes) {
        batches.batchUpdate("""
                INSERT INTO price_history (instrument_id, price_date, price) VALUES (?, ?, ?)
                ON CONFLICT (instrument_id, price_date) DO UPDATE SET price = excluded.price
                    WHERE price_history.price IS DISTINCT FROM excluded.price
                """, quotes, 500, (statement, quote) -> {
            statement.setLong(1, quote.instrumentId());
            statement.setObject(2, quote.date());
            statement.setBigDecimal(3, quote.price());
        });
    }
}
