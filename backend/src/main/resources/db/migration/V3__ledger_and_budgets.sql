CREATE TABLE import_batches (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id),
    source VARCHAR(15) NOT NULL CHECK (source IN ('GENERIC', 'ZERODHA', 'GROWW')),
    status VARCHAR(15) NOT NULL DEFAULT 'PREVIEW' CHECK (status IN ('PREVIEW', 'COMMITTED', 'FAILED')),
    total_rows INTEGER NOT NULL DEFAULT 0,
    imported_rows INTEGER NOT NULL DEFAULT 0,
    duplicate_rows INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (user_id, id)
);

CREATE TABLE transactions (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id),
    account_id BIGINT NOT NULL,
    category_id BIGINT REFERENCES categories(id),
    import_batch_id BIGINT,
    amount NUMERIC(19,4) NOT NULL CHECK (amount > 0),
    type VARCHAR(15) NOT NULL CHECK (type IN ('INCOME', 'EXPENSE', 'TRANSFER_OUT', 'TRANSFER_IN')),
    txn_date DATE NOT NULL,
    description VARCHAR(255) NOT NULL,
    merchant VARCHAR(150),
    notes VARCHAR(1000),
    dedupe_hash CHAR(64),
    transfer_group UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (user_id, account_id) REFERENCES accounts(user_id, id),
    FOREIGN KEY (user_id, import_batch_id) REFERENCES import_batches(user_id, id),
    CHECK (
        (transfer_group IS NULL AND category_id IS NOT NULL AND type IN ('INCOME', 'EXPENSE'))
        OR (transfer_group IS NOT NULL AND category_id IS NULL AND type IN ('TRANSFER_OUT', 'TRANSFER_IN'))
    ),
    UNIQUE (user_id, transfer_group, type)
);

CREATE INDEX idx_transactions_user_date ON transactions (user_id, txn_date DESC, id DESC);
CREATE INDEX idx_transactions_account ON transactions (user_id, account_id);
CREATE INDEX idx_transactions_budget ON transactions (user_id, category_id, txn_date) WHERE type = 'EXPENSE';
CREATE INDEX idx_transactions_dedupe ON transactions (user_id, dedupe_hash) WHERE dedupe_hash IS NOT NULL;
CREATE INDEX idx_transactions_import ON transactions (user_id, import_batch_id) WHERE import_batch_id IS NOT NULL;

CREATE TABLE transaction_audit (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id),
    transaction_id BIGINT NOT NULL,
    operation VARCHAR(6) NOT NULL CHECK (operation IN ('UPDATE', 'DELETE')),
    before_state JSONB NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_transaction_audit_user ON transaction_audit (user_id, transaction_id, changed_at);

CREATE TABLE budgets (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id),
    category_id BIGINT NOT NULL REFERENCES categories(id),
    period DATE NOT NULL CHECK (EXTRACT(DAY FROM period) = 1),
    limit_amount NUMERIC(19,4) NOT NULL CHECK (limit_amount > 0),
    UNIQUE (user_id, category_id, period)
);
CREATE INDEX idx_budgets_user_period ON budgets (user_id, period);
