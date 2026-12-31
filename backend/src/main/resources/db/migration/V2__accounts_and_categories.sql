ALTER TABLE accounts
    ADD COLUMN created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD CONSTRAINT uq_accounts_user_name UNIQUE (user_id, name),
    ADD CONSTRAINT uq_accounts_user_id UNIQUE (user_id, id),
    ADD CONSTRAINT ck_accounts_type CHECK (type IN ('BANK', 'CASH', 'CREDIT_CARD', 'WALLET')),
    ADD CONSTRAINT ck_accounts_currency CHECK (currency = 'INR');

CREATE TABLE categories (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT REFERENCES users(id),
    name VARCHAR(100) NOT NULL,
    parent_id BIGINT REFERENCES categories(id),
    type VARCHAR(10) NOT NULL CHECK (type IN ('INCOME', 'EXPENSE')),
    UNIQUE NULLS NOT DISTINCT (user_id, type, parent_id, name)
);

CREATE INDEX idx_categories_user ON categories (user_id, id);

INSERT INTO categories (name, type) VALUES
    ('Salary', 'INCOME'), ('Interest', 'INCOME'), ('Other income', 'INCOME'),
    ('Groceries', 'EXPENSE'), ('Housing', 'EXPENSE'), ('Transport', 'EXPENSE'),
    ('Utilities', 'EXPENSE'), ('Dining out', 'EXPENSE'), ('Shopping', 'EXPENSE'),
    ('Health', 'EXPENSE'), ('Entertainment', 'EXPENSE'), ('Other expenses', 'EXPENSE');
