CREATE TABLE statement_rules (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id),
    match_text VARCHAR(255) NOT NULL,
    account_id BIGINT,
    category_id BIGINT REFERENCES categories(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id, account_id) REFERENCES accounts(user_id, id) ON DELETE CASCADE,
    CHECK ((account_id IS NULL) <> (category_id IS NULL)),
    UNIQUE NULLS NOT DISTINCT (user_id, match_text, account_id, category_id)
);
