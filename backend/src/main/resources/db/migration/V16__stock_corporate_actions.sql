CREATE TABLE stock_corporate_actions (
    user_id BIGINT NOT NULL REFERENCES users(id),
    legacy_instrument_id BIGINT NOT NULL REFERENCES instruments(id),
    current_instrument_id BIGINT NOT NULL REFERENCES instruments(id),
    effective_date DATE NOT NULL,
    split_ratio NUMERIC(10,6) NOT NULL CHECK (split_ratio > 0),
    bonus_date DATE,
    bonus_per_share NUMERIC(10,6),
    PRIMARY KEY (user_id, legacy_instrument_id),
    UNIQUE (user_id, current_instrument_id),
    CHECK (legacy_instrument_id <> current_instrument_id),
    CHECK ((bonus_date IS NULL AND bonus_per_share IS NULL)
        OR (bonus_date IS NOT NULL AND bonus_per_share IS NOT NULL
            AND bonus_date >= effective_date AND bonus_per_share > 0))
);
