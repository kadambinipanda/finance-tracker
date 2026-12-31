ALTER TABLE import_batches DROP CONSTRAINT import_batches_source_check;
ALTER TABLE import_batches ADD CONSTRAINT import_batches_source_check
    CHECK (source IN ('GENERIC', 'ZERODHA', 'GROWW', 'BANK_STATEMENT'));

ALTER TABLE transactions ADD COLUMN statement_reference CHAR(64);
CREATE INDEX idx_transactions_statement_reference
    ON transactions (user_id, account_id, statement_reference) WHERE statement_reference IS NOT NULL;
