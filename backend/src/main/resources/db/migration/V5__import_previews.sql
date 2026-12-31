CREATE TABLE import_previews (
    user_id BIGINT NOT NULL,
    batch_id BIGINT NOT NULL,
    rows JSONB NOT NULL,
    PRIMARY KEY (user_id, batch_id),
    FOREIGN KEY (user_id, batch_id) REFERENCES import_batches(user_id, id) ON DELETE CASCADE
);
