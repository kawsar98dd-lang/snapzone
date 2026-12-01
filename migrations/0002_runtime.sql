ALTER TABLE devices ADD COLUMN access_hash TEXT;
ALTER TABLE devices ADD COLUMN access_expires_at INTEGER;
CREATE UNIQUE INDEX devices_access ON devices(access_hash);
ALTER TABLE accounts ADD COLUMN flood_until INTEGER NOT NULL DEFAULT 0;
ALTER TABLE jobs ADD COLUMN safe_error TEXT;
CREATE TABLE auth_flows (id TEXT PRIMARY KEY, device_id TEXT NOT NULL REFERENCES devices(id), status TEXT NOT NULL, expires_at INTEGER NOT NULL);
CREATE TABLE payment_requests (id TEXT PRIMARY KEY, channel TEXT NOT NULL, reference TEXT NOT NULL, amount_minor INTEGER NOT NULL CHECK(amount_minor>0), created_at INTEGER NOT NULL, UNIQUE(channel,reference));
CREATE TABLE revoked_sessions (account_id TEXT PRIMARY KEY, revoked_at INTEGER NOT NULL);
