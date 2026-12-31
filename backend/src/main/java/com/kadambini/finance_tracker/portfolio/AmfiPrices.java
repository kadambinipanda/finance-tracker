package com.kadambini.finance_tracker.portfolio;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

@Service
class AmfiPrices implements PriceProvider {
    private final JdbcClient db;
    private final JdbcTemplate batches;

    AmfiPrices(JdbcClient db, JdbcTemplate batches) {
        this.db = db;
        this.batches = batches;
    }

    @Override
    public InstrumentService.Type type() {
        return InstrumentService.Type.MF;
    }

    @Override
    public List<Quote> latest(long user, List<Long> ids, LocalDate asOf) {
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
                """, quotes, 500, (statement, quote) -> {
            statement.setLong(1, quote.instrumentId());
            statement.setObject(2, quote.date());
            statement.setBigDecimal(3, quote.price());
        });
    }

}
