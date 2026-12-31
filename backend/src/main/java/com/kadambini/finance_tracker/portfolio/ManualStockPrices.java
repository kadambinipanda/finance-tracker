package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Money;
import jakarta.validation.constraints.NotNull;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

@Service
class ManualStockPrices implements PriceProvider {
    record Input(@NotNull Long instrumentId, @NotNull LocalDate date, @NotNull BigDecimal price) {}

    private final JdbcClient db;
    private final InstrumentService instruments;

    ManualStockPrices(JdbcClient db, InstrumentService instruments) {
        this.db = db;
        this.instruments = instruments;
    }

    @Override
    public InstrumentService.Type type() {
        return InstrumentService.Type.STOCK;
    }

    @Override
    public List<Quote> latest(long user, List<Long> ids, LocalDate asOf) {
        return db.sql("""
                WITH overrides AS (
                    SELECT DISTINCT ON (instrument_id) instrument_id, price_date, price, true AS manual
                    FROM manual_stock_prices WHERE user_id = :user AND instrument_id IN (:ids) AND price_date <= :asOf
                    ORDER BY instrument_id, price_date DESC
                ), market AS (
                    SELECT DISTINCT ON (instrument_id) instrument_id, price_date, price, false AS manual
                    FROM price_history WHERE instrument_id IN (:ids) AND price_date <= :asOf
                    ORDER BY instrument_id, price_date DESC
                )
                SELECT DISTINCT ON (instrument_id) instrument_id, price_date AS date, price
                FROM (SELECT * FROM overrides UNION ALL SELECT * FROM market) AS quotes
                ORDER BY instrument_id, price_date DESC, manual DESC
                """).param("user", user).param("ids", ids).param("asOf", asOf).query(Quote.class).list();
    }

    Quote put(long user, Input input) {
        if (instruments.require(input.instrumentId()).type() != type()) {
            throw Api.invalid("Enter manual prices for listed stocks. Mutual fund NAVs come from AMFI.");
        }
        if (input.date().isAfter(LocalDate.now(ZoneOffset.UTC))) {
            throw Api.invalid("Use today's date or an earlier quote date.");
        }
        return db.sql("""
                INSERT INTO manual_stock_prices (user_id, instrument_id, price_date, price)
                VALUES (:user, :instrument, :date, :price)
                ON CONFLICT (user_id, instrument_id, price_date) DO UPDATE SET price = excluded.price
                RETURNING instrument_id, price_date AS date, price
                """).param("user", user).param("instrument", input.instrumentId()).param("date", input.date())
                .param("price", Money.positive(input.price())).query(Quote.class).single();
    }
}
