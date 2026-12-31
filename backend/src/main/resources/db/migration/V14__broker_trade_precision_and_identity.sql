ALTER TABLE investment_transactions
    ALTER COLUMN price TYPE NUMERIC(21,6),
    ADD COLUMN stock_isin VARCHAR(12) CHECK (stock_isin ~ '^IN[A-Z0-9]{10}$'),
    ADD COLUMN execution_exchange VARCHAR(5) CHECK (execution_exchange IN ('NSE', 'BSE'));

CREATE INDEX idx_investment_stock_isin ON investment_transactions (user_id, stock_isin)
    WHERE stock_isin IS NOT NULL;
