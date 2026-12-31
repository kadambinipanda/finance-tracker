CREATE TABLE import_templates (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    source VARCHAR(15) NOT NULL CHECK (source IN ('EXCEL', 'GENERIC', 'ZERODHA', 'GROWW')),
    name VARCHAR(100) NOT NULL,
    headers JSONB NOT NULL,
    mapping JSONB NOT NULL,
    UNIQUE (user_id, source, name)
);

ALTER TABLE import_batches DROP CONSTRAINT import_batches_status_check,
    ADD CONSTRAINT import_batches_status_check CHECK (status IN ('PREVIEW', 'COMMITTED', 'FAILED', 'UNDONE'));
