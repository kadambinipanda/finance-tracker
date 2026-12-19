CREATE TABLE users (
                       id            BIGSERIAL PRIMARY KEY,
                       email         VARCHAR(255) NOT NULL UNIQUE,
                       password_hash VARCHAR(255) NOT NULL,
                       created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE accounts (
                          id              BIGSERIAL PRIMARY KEY,
                          user_id         BIGINT NOT NULL REFERENCES users(id),
                          name            VARCHAR(100) NOT NULL,
                          type            VARCHAR(20) NOT NULL,
                          opening_balance NUMERIC(19,4) NOT NULL DEFAULT 0,
                          currency        CHAR(3) NOT NULL DEFAULT 'INR'
);
CREATE INDEX idx_accounts_user ON accounts(user_id);