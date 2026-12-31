ALTER TABLE statement_rules
    ADD COLUMN source_account_id BIGINT,
    ADD FOREIGN KEY (user_id, source_account_id) REFERENCES accounts(user_id, id) ON DELETE CASCADE,
    ADD CHECK (source_account_id IS NULL OR account_id IS NULL OR source_account_id <> account_id),
    DROP CONSTRAINT statement_rules_user_id_match_text_account_id_category_id_key,
    ADD UNIQUE NULLS NOT DISTINCT (user_id, match_text, account_id, category_id, source_account_id);
