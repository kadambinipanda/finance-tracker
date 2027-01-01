-- AMFI puts these plans under Index Funds. The AMC's scheme document identifies
-- the Nifty Smallcap 250 fund as a domestic equity index fund.
-- https://www.motilaloswalmf.com/CMS/assets/uploads/Documents/f142c-motilal-oswal-nifty-smallcap-250-index-fund.pdf
INSERT INTO instruments (type, code, name, exchange, asset_class)
VALUES
    ('MF', '147623', 'Motilal Oswal Nifty Smallcap 250 Index Fund - Direct Plan - Growth', NULL, 'EQUITY'),
    ('MF', '147624', 'Motilal Oswal Nifty Smallcap 250 Index Fund - Regular Plan - Growth', NULL, 'EQUITY')
ON CONFLICT (type, code, exchange) DO UPDATE SET asset_class = EXCLUDED.asset_class
WHERE instruments.asset_class = 'OTHER';
