ALTER TABLE stock_corporate_actions
    DROP CONSTRAINT stock_corporate_actions_check,
    ADD CONSTRAINT stock_corporate_actions_distinct_or_bonus
        CHECK (legacy_instrument_id <> current_instrument_id OR (split_ratio = 1 AND bonus_date IS NOT NULL));

CREATE TABLE stock_intraday_matches (
    user_id BIGINT NOT NULL REFERENCES users(id),
    purchase_id BIGINT NOT NULL REFERENCES investment_transactions(id),
    sale_id BIGINT NOT NULL REFERENCES investment_transactions(id),
    PRIMARY KEY (user_id, sale_id),
    UNIQUE (user_id, purchase_id),
    CHECK (purchase_id <> sale_id)
);
