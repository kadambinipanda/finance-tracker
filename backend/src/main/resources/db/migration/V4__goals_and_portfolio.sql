CREATE TABLE instruments (
    id BIGSERIAL PRIMARY KEY,
    type VARCHAR(5) NOT NULL CHECK (type IN ('STOCK', 'MF')),
    code VARCHAR(40) NOT NULL,
    name VARCHAR(200) NOT NULL,
    exchange VARCHAR(5) CHECK (exchange IN ('NSE', 'BSE')),
    asset_class VARCHAR(25) NOT NULL CHECK (asset_class IN ('EQUITY', 'DEBT', 'GOLD', 'HYBRID', 'OTHER')),
    CHECK ((type = 'STOCK' AND exchange IS NOT NULL) OR (type = 'MF' AND exchange IS NULL)),
    UNIQUE NULLS NOT DISTINCT (type, code, exchange)
);
CREATE INDEX idx_instruments_code ON instruments (code);

CREATE TABLE investment_transactions (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id),
    instrument_id BIGINT NOT NULL REFERENCES instruments(id),
    type VARCHAR(10) NOT NULL CHECK (type IN ('BUY', 'SELL', 'SIP', 'DIVIDEND')),
    units NUMERIC(19,6) NOT NULL CHECK (units > 0),
    price NUMERIC(19,4) NOT NULL CHECK (price > 0),
    fees NUMERIC(19,4) NOT NULL CHECK (fees >= 0),
    txn_date DATE NOT NULL,
    dedupe_hash CHAR(64) NOT NULL,
    import_batch_id BIGINT,
    FOREIGN KEY (user_id, import_batch_id) REFERENCES import_batches(user_id, id)
);
CREATE INDEX idx_investments_user_instrument ON investment_transactions (user_id, instrument_id, txn_date, id);
CREATE INDEX idx_investments_dedupe ON investment_transactions (user_id, dedupe_hash);
CREATE INDEX idx_investments_import ON investment_transactions (user_id, import_batch_id) WHERE import_batch_id IS NOT NULL;

CREATE TABLE price_history (
    instrument_id BIGINT NOT NULL REFERENCES instruments(id),
    price_date DATE NOT NULL,
    price NUMERIC(19,4) NOT NULL CHECK (price > 0),
    PRIMARY KEY (instrument_id, price_date)
);

CREATE TABLE manual_stock_prices (
    user_id BIGINT NOT NULL REFERENCES users(id),
    instrument_id BIGINT NOT NULL REFERENCES instruments(id),
    price_date DATE NOT NULL,
    price NUMERIC(19,4) NOT NULL CHECK (price > 0),
    PRIMARY KEY (user_id, instrument_id, price_date)
);

CREATE TABLE target_allocations (
    user_id BIGINT NOT NULL REFERENCES users(id),
    asset_class VARCHAR(25) NOT NULL CHECK (asset_class IN ('EQUITY', 'DEBT', 'GOLD', 'HYBRID', 'OTHER')),
    target_percent NUMERIC(7,4) NOT NULL CHECK (target_percent BETWEEN 0 AND 100),
    drift_threshold NUMERIC(7,4) NOT NULL CHECK (drift_threshold BETWEEN 0 AND 100),
    PRIMARY KEY (user_id, asset_class)
);

CREATE TABLE goals (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id),
    name VARCHAR(100) NOT NULL,
    target_amount NUMERIC(19,4) NOT NULL CHECK (target_amount > 0),
    target_date DATE NOT NULL,
    expected_return NUMERIC(7,4) NOT NULL CHECK (expected_return > -100),
    inflation_rate NUMERIC(7,4) NOT NULL CHECK (inflation_rate > -100),
    priority VARCHAR(10) NOT NULL CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH')),
    status VARCHAR(10) NOT NULL CHECK (status IN ('ACTIVE', 'COMPLETED', 'PAUSED')),
    current_savings NUMERIC(19,4) NOT NULL CHECK (current_savings >= 0),
    monthly_contribution NUMERIC(19,4) NOT NULL CHECK (monthly_contribution >= 0),
    UNIQUE (user_id, id)
);

CREATE TABLE goal_allocations (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id),
    goal_id BIGINT NOT NULL,
    account_id BIGINT,
    instrument_id BIGINT REFERENCES instruments(id),
    percent NUMERIC(7,4) NOT NULL CHECK (percent > 0 AND percent <= 100),
    FOREIGN KEY (user_id, goal_id) REFERENCES goals(user_id, id) ON DELETE CASCADE,
    FOREIGN KEY (user_id, account_id) REFERENCES accounts(user_id, id),
    CHECK (num_nonnulls(account_id, instrument_id) = 1),
    UNIQUE NULLS NOT DISTINCT (user_id, goal_id, account_id, instrument_id)
);
CREATE INDEX idx_goals_user_status ON goals (user_id, status, target_date);
CREATE INDEX idx_goal_allocations_account ON goal_allocations (user_id, account_id) WHERE account_id IS NOT NULL;
