ALTER TABLE stock_corporate_actions
    ADD COLUMN current_isin VARCHAR(12) CHECK (current_isin ~ '^IN[A-Z0-9]{10}$'),
    DROP CONSTRAINT stock_corporate_actions_distinct_or_bonus,
    ADD CONSTRAINT stock_corporate_actions_supported_identity
        CHECK (legacy_instrument_id <> current_instrument_id OR current_isin IS NOT NULL
               OR (split_ratio = 1 AND bonus_date IS NOT NULL));

CREATE TABLE stock_corporate_action_catalogue (
    previous_isin VARCHAR(12) NOT NULL CHECK (previous_isin ~ '^IN[A-Z0-9]{10}$'),
    current_isin VARCHAR(12) NOT NULL CHECK (current_isin ~ '^IN[A-Z0-9]{10}$'),
    effective_date DATE NOT NULL,
    split_ratio NUMERIC(10,6) NOT NULL CHECK (split_ratio > 0),
    bonus_date DATE,
    bonus_per_share NUMERIC(10,6),
    source_url TEXT NOT NULL CHECK (source_url LIKE 'https://%'),
    PRIMARY KEY (current_isin, effective_date),
    CHECK ((bonus_date IS NULL AND bonus_per_share IS NULL)
        OR (bonus_date IS NOT NULL AND bonus_per_share IS NOT NULL
            AND bonus_date >= effective_date AND bonus_per_share > 0))
);

-- Public issuer and exchange filings. These rows contain no account or trade data.
INSERT INTO stock_corporate_action_catalogue
    (previous_isin, current_isin, effective_date, split_ratio, bonus_date, bonus_per_share, source_url)
VALUES
    ('INE296A01024', 'INE296A01032', '2025-06-16', 2, '2025-06-17', 4,
     'https://nsearchives.nseindia.com/content/circulars/FAOP68462.pdf'),
    ('INE200M01021', 'INE200M01039', '2024-09-12', 2.5, NULL, NULL,
     'https://nsearchives.nseindia.com/content/circulars/CML63833.pdf'),
    ('INE040A01034', 'INE040A01034', '2025-08-27', 1, '2025-08-28', 1,
     'https://nsearchives.nseindia.com/corporate/HDFCBANK_28082025112521_SE_Disclosure_-_Allotment-_Aug_28_2025.pdf'),
    ('INE208A01029', 'INE208A01029', '2025-07-16', 1, '2025-07-17', 1,
     'https://nsearchives.nseindia.com/corporate/ASHOKLEY_09072025110253_27_Bonus_Recorddate_intimation.pdf');
