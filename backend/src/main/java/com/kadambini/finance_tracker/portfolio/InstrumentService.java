package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Api;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class InstrumentService {
    public enum Type { STOCK, MF }
    public enum Exchange { NSE, BSE }
    public enum AssetClass { EQUITY, DEBT, GOLD, HYBRID, OTHER }

    public record Input(@NotNull Type type, @NotBlank @Size(max = 40) String code,
                        @NotBlank @Size(max = 200) String name, Exchange exchange, @NotNull AssetClass assetClass) {
        public Key key() { return new Key(type, code, exchange); }
    }
    public record Instrument(long id, Type type, String code, String name, Exchange exchange, AssetClass assetClass) {
        public Key key() { return new Key(type, code, exchange); }
    }
    public record Key(Type type, String code, Exchange exchange) {}
    record HeldStock(long id, String code, Exchange exchange, String isin) {}

    private final JdbcClient db;
    private final JdbcTemplate batches;

    InstrumentService(JdbcClient db, JdbcTemplate batches) {
        this.db = db;
        this.batches = batches;
    }

    Api.Page<Instrument> search(String query, Type type, int page, int size) {
        int offset = Api.Page.offset(page, size);
        String search = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        String filter = """
                 FROM instruments WHERE (:type = '' OR type = :type)
                    AND (strpos(lower(code), :search) > 0 OR strpos(lower(name), :search) > 0)
                """;
        String kind = type == null ? "" : type.name();
        var items = db.sql("SELECT *" + filter + " ORDER BY name, id LIMIT :size OFFSET :offset")
                .param("type", kind).param("search", search).param("size", size).param("offset", offset)
                .query(Instrument.class).list();
        long total = db.sql("SELECT COUNT(*)" + filter).param("type", kind).param("search", search)
                .query(Long.class).single();
        return new Api.Page<>(items, page, size, total);
    }

    Instrument create(Input input) {
        String code = code(input.code());
        if (input.type() == Type.MF && (!code.matches("[0-9]+") || input.exchange() != null)) {
            throw Api.invalid("Use the numeric AMFI scheme code for a mutual fund.");
        }
        if (input.type() == Type.STOCK && input.exchange() == null) {
            throw Api.invalid("Select NSE or BSE for a stock.");
        }
        try {
            return db.sql("""
                    INSERT INTO instruments (type, code, name, exchange, asset_class)
                    VALUES (:type, :code, :name, :exchange, :asset) RETURNING *
                    """).param("type", input.type().name()).param("code", code).param("name", input.name().strip())
                    .param("exchange", input.exchange() == null ? null : input.exchange().name())
                    .param("asset", input.assetClass().name()).query(Instrument.class).single();
        } catch (DuplicateKeyException exception) {
            throw Api.conflict("This instrument is already in the catalogue.");
        }
    }

    public Instrument require(long id) {
        return db.sql("SELECT * FROM instruments WHERE id = :id")
                .param("id", id).query(Instrument.class).optional().orElseThrow(() -> Api.missing("Instrument"));
    }

    public Map<Long, Instrument> byIds(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return db.sql("SELECT * FROM instruments WHERE id IN (:ids)").param("ids", ids).query(Instrument.class)
                .list().stream().collect(Collectors.toMap(Instrument::id, item -> item));
    }

    public Map<String, List<Instrument>> byCodes(Collection<String> codes) {
        if (codes.isEmpty()) {
            return Map.of();
        }
        return db.sql("SELECT * FROM instruments WHERE code IN (:codes)").param("codes", codes)
                .query(Instrument.class).list().stream().collect(Collectors.groupingBy(Instrument::code));
    }

    public Map<String, List<Long>> importedStockPositions(long user, Collection<String> isins) {
        if (isins.isEmpty()) return Map.of();
        return db.sql("""
                SELECT DISTINCT stock_isin, instrument_id FROM investment_transactions
                WHERE user_id = :user AND stock_isin IN (:isins)
                UNION
                SELECT current_isin, current_instrument_id FROM stock_corporate_actions
                WHERE user_id = :user AND current_isin IN (:isins)
                """).param("user", user).param("isins", isins)
                .query((row, index) -> Map.entry(row.getString("stock_isin"), row.getLong("instrument_id")))
                .list().stream().collect(Collectors.groupingBy(Map.Entry::getKey,
                        Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
    }

    List<HeldStock> heldStocks(Long user, LocalDate asOf) {
        return db.sql("""
                WITH trades AS (
                    SELECT t.user_id, COALESCE(a.current_instrument_id, t.instrument_id) AS instrument_id,
                           COALESCE(a.current_isin, CASE WHEN a.current_instrument_id IS NULL
                               OR a.current_instrument_id = t.instrument_id THEN t.stock_isin END) AS isin,
                           (CASE WHEN t.type = 'SELL' THEN -t.units ELSE t.units END)
                             * CASE WHEN t.txn_date < a.effective_date THEN a.split_ratio ELSE 1 END
                             * CASE WHEN t.txn_date < a.effective_date AND a.bonus_date <= :asOf
                                    THEN 1 + a.bonus_per_share ELSE 1 END AS units
                    FROM investment_transactions t JOIN instruments i ON i.id = t.instrument_id
                    LEFT JOIN stock_corporate_actions a ON a.user_id = t.user_id
                        AND a.legacy_instrument_id = t.instrument_id AND a.effective_date <= :asOf
                    WHERE i.type = 'STOCK' AND t.type IN ('BUY', 'SIP', 'SELL') AND t.txn_date <= :asOf
                        AND (CAST(:user AS BIGINT) IS NULL OR t.user_id = :user)
                ), positions AS (
                    SELECT user_id, instrument_id, CASE WHEN count(DISTINCT isin) = 1 THEN min(isin) END AS isin
                    FROM trades GROUP BY user_id, instrument_id HAVING sum(units) > 0
                )
                SELECT i.id, i.code, i.exchange,
                       CASE WHEN count(DISTINCT p.isin) = 1 THEN min(p.isin) END AS isin
                FROM positions p JOIN instruments i ON i.id = p.instrument_id
                GROUP BY i.id, i.code, i.exchange ORDER BY i.id
                """).param("user", user).param("asOf", asOf).query(HeldStock.class).list();
    }

    public Map<Key, Instrument> ensureImported(Collection<Input> inputs) {
        if (inputs.isEmpty()) return Map.of();
        var ordered = inputs.stream().sorted(Comparator.comparing(Input::type).thenComparing(Input::code)
                .thenComparing(Input::exchange, Comparator.nullsFirst(Comparator.naturalOrder()))).toList();
        batches.batchUpdate("""
                INSERT INTO instruments (type, code, name, exchange, asset_class) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (type, code, exchange) DO NOTHING
                """, ordered, 500, (statement, input) -> {
            statement.setString(1, input.type().name());
            statement.setString(2, input.code());
            statement.setString(3, input.name());
            statement.setString(4, input.exchange() == null ? null : input.exchange().name());
            statement.setString(5, input.assetClass().name());
        });
        var keys = ordered.stream().map(Input::key).collect(Collectors.toSet());
        return byCodes(ordered.stream().map(Input::code).distinct().toList()).values().stream().flatMap(List::stream)
                .filter(item -> keys.contains(item.key())).collect(Collectors.toMap(Instrument::key, item -> item));
    }

    Map<String, Long> mutualFunds() {
        return db.sql("SELECT code, id FROM instruments WHERE type = 'MF'")
                .query((row, index) -> Map.entry(row.getString("code"), row.getLong("id"))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    Map<String, Long> heldMutualFunds(long user, LocalDate asOf) {
        return db.sql("""
                SELECT i.code, i.id
                FROM investment_transactions t JOIN instruments i ON i.id = t.instrument_id
                WHERE t.user_id = :user AND t.txn_date <= :asOf
                    AND t.type IN ('BUY', 'SIP', 'SELL') AND i.type = 'MF'
                GROUP BY i.id, i.code
                HAVING sum(CASE t.type WHEN 'SELL' THEN -t.units ELSE t.units END) > 0
                """).param("user", user).param("asOf", asOf)
                .query((row, index) -> Map.entry(row.getString("code"), row.getLong("id"))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public static String code(String input) {
        return input.strip().toUpperCase(Locale.ROOT);
    }
}
