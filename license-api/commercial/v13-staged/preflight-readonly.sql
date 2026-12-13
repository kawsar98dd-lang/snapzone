-- READ ONLY. Run each query separately on the existing PRIMARY commercial D1.
-- Do not paste raw grants, digests, fingerprints, secrets or customer rows into chat.
SELECT type,name FROM sqlite_schema WHERE name LIKE 'commercial_%' ORDER BY type,name;
SELECT name,sql FROM sqlite_schema WHERE type IN ('table','trigger','index','view') AND name LIKE 'commercial_%' ORDER BY name;
PRAGMA table_info(commercial_licenses);
PRAGMA table_info(commercial_devices);
PRAGMA foreign_key_check;
SELECT count(*) AS customers FROM commercial_customers;
SELECT count(*) AS licenses FROM commercial_licenses;
SELECT count(*) AS active_devices FROM commercial_devices WHERE revoked_at IS NULL;
SELECT count(*) AS activation_grants FROM commercial_activation_grants;
SELECT count(*) AS lease_receipts FROM commercial_lease_issuances;
