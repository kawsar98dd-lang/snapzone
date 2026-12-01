-- Illustrative SQLite/D1 baseline. Implementation must add migrations and validate in D1.
PRAGMA foreign_keys = ON;
CREATE TABLE deployment (id TEXT PRIMARY KEY, mode TEXT NOT NULL CHECK(mode IN ('personal','customer')), paused INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL);
CREATE TABLE devices (id TEXT PRIMARY KEY, refresh_hash TEXT UNIQUE, revoked_at INTEGER, created_at INTEGER NOT NULL);
CREATE TABLE enrollment (token_hash TEXT PRIMARY KEY, expires_at INTEGER NOT NULL, redeemed_at INTEGER);
CREATE TABLE accounts (id TEXT PRIMARY KEY, telegram_user_id TEXT UNIQUE, masked_phone TEXT, status TEXT NOT NULL, created_at INTEGER NOT NULL, revoked_at INTEGER);
CREATE TABLE vault (account_id TEXT PRIMARY KEY REFERENCES accounts(id), ciphertext BLOB NOT NULL, nonce BLOB NOT NULL, key_id TEXT NOT NULL, updated_at INTEGER NOT NULL, UNIQUE(key_id,nonce));
CREATE TABLE groups (id TEXT PRIMARY KEY, account_id TEXT NOT NULL REFERENCES accounts(id), peer_type TEXT NOT NULL, peer_id TEXT NOT NULL, title TEXT NOT NULL, username TEXT, permission TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 0, synced_at INTEGER NOT NULL, UNIQUE(account_id,peer_type,peer_id), UNIQUE(id,account_id));
CREATE TABLE media (id TEXT PRIMARY KEY, object_key TEXT NOT NULL UNIQUE, sha256 TEXT, size_bytes INTEGER NOT NULL CHECK(size_bytes>=0), mime TEXT NOT NULL, state TEXT NOT NULL, created_at INTEGER NOT NULL);
CREATE TABLE posts (id TEXT PRIMARY KEY, body TEXT NOT NULL DEFAULT '', version INTEGER NOT NULL DEFAULT 1, created_at INTEGER NOT NULL);
CREATE TABLE post_media (post_id TEXT REFERENCES posts(id), media_id TEXT REFERENCES media(id), position INTEGER NOT NULL, PRIMARY KEY(post_id,position));
CREATE TABLE templates (id TEXT PRIMARY KEY, name TEXT NOT NULL, post_id TEXT NOT NULL REFERENCES posts(id), created_at INTEGER NOT NULL);
CREATE TABLE schedules (id TEXT PRIMARY KEY, post_id TEXT NOT NULL REFERENCES posts(id), version INTEGER NOT NULL DEFAULT 1, rule_json TEXT NOT NULL, timezone TEXT NOT NULL, next_due INTEGER, state TEXT NOT NULL, missed_policy TEXT NOT NULL DEFAULT 'skip');
CREATE TABLE schedule_targets (schedule_id TEXT REFERENCES schedules(id), account_id TEXT REFERENCES accounts(id), group_id TEXT, PRIMARY KEY(schedule_id,account_id,group_id), FOREIGN KEY(group_id,account_id) REFERENCES groups(id,account_id));
CREATE TABLE worker_lease (deployment_id TEXT PRIMARY KEY REFERENCES deployment(id), instance_id TEXT NOT NULL, generation INTEGER NOT NULL, expires_at INTEGER NOT NULL, heartbeat_at INTEGER NOT NULL);
CREATE TABLE jobs (id TEXT PRIMARY KEY, schedule_id TEXT REFERENCES schedules(id), schedule_version INTEGER, post_id TEXT NOT NULL REFERENCES posts(id), account_id TEXT NOT NULL REFERENCES accounts(id), group_id TEXT NOT NULL, occurrence_at INTEGER NOT NULL, due_at INTEGER NOT NULL, state TEXT NOT NULL CHECK(state IN ('queued','leased','sending','sent','retry_wait','failed','uncertain','cancelled','blocked')), idempotency_key TEXT NOT NULL UNIQUE, lease_until INTEGER, fence INTEGER, attempt_id TEXT, attempt_count INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL, FOREIGN KEY(group_id,account_id) REFERENCES groups(id,account_id), UNIQUE(schedule_id,occurrence_at,account_id,group_id));
CREATE INDEX jobs_due ON jobs(state,due_at,id);
CREATE INDEX jobs_account ON jobs(account_id,state);
CREATE INDEX schedules_due ON schedules(state,next_due);
CREATE TABLE job_attempts (id TEXT PRIMARY KEY, job_id TEXT NOT NULL REFERENCES jobs(id), started_at INTEGER NOT NULL, finished_at INTEGER, outcome TEXT, error_code TEXT, telegram_message_id TEXT);
CREATE TABLE idempotency (scope TEXT NOT NULL, key TEXT NOT NULL, request_hash TEXT NOT NULL, response_json TEXT, expires_at INTEGER NOT NULL, PRIMARY KEY(scope,key));
CREATE TABLE audit_logs (id TEXT PRIMARY KEY, actor TEXT NOT NULL, action TEXT NOT NULL, target_id TEXT, created_at INTEGER NOT NULL);
CREATE INDEX audit_age ON audit_logs(created_at);
CREATE TABLE notifications (id TEXT PRIMARY KEY, kind TEXT NOT NULL, safe_message TEXT NOT NULL, created_at INTEGER NOT NULL, read_at INTEGER);
CREATE TABLE entitlement_cache (deployment_id TEXT PRIMARY KEY REFERENCES deployment(id), signed_token TEXT NOT NULL, expires_at INTEGER NOT NULL);
-- Separate central license DB: deployments, payments (unique channel/ref), entitlement versions, owner audit.
-- Never put central customer session or media data in that DB.
