ALTER TABLE categories DROP CONSTRAINT categories_type_check,
    ADD CONSTRAINT categories_type_check CHECK (type IN ('INCOME', 'EXPENSE', 'SAVINGS'));

ALTER TABLE transactions DROP CONSTRAINT transactions_type_check,
    DROP CONSTRAINT transactions_check,
    ADD CONSTRAINT transactions_type_check CHECK (type IN ('INCOME', 'EXPENSE', 'SAVINGS', 'TRANSFER_OUT', 'TRANSFER_IN')),
    ADD CONSTRAINT transactions_check CHECK (
        (transfer_group IS NULL AND category_id IS NOT NULL AND type IN ('INCOME', 'EXPENSE', 'SAVINGS'))
        OR (transfer_group IS NOT NULL AND category_id IS NULL AND type IN ('TRANSFER_OUT', 'TRANSFER_IN'))
    );

INSERT INTO categories (name, type) VALUES ('Brokerage', 'SAVINGS'), ('PPF', 'SAVINGS'), ('Other savings', 'SAVINGS');
