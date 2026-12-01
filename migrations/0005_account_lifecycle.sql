-- Additive lifecycle constraints. No live Telegram credentials or challenge payloads.
CREATE INDEX groups_account_permission ON groups(account_id,permission,enabled);
CREATE INDEX accounts_revoked ON accounts(revoked_at,id);
CREATE TABLE account_sync_runs (
 id TEXT PRIMARY KEY, account_id TEXT NOT NULL REFERENCES accounts(id),
 source TEXT NOT NULL CHECK(source='demo'), synced_at INTEGER NOT NULL,
 target_count INTEGER NOT NULL CHECK(target_count>=0)
);
CREATE INDEX account_sync_history ON account_sync_runs(account_id,synced_at);
-- Revocation is terminal and blocks all future use of this account identity.
CREATE TRIGGER account_no_unrevoke BEFORE UPDATE ON accounts
WHEN OLD.revoked_at IS NOT NULL AND (NEW.revoked_at IS NULL OR NEW.status<>'revoked')
BEGIN SELECT RAISE(ABORT,'account_revoked'); END;
CREATE TRIGGER account_revoke_cleanup AFTER UPDATE OF revoked_at ON accounts
WHEN OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL
BEGIN
 INSERT OR IGNORE INTO revoked_sessions(account_id,revoked_at) VALUES(NEW.id,NEW.revoked_at);
 DELETE FROM vault WHERE account_id=NEW.id;
 UPDATE jobs SET state='cancelled',safe_error='ACCOUNT_REVOKED',updated_at=NEW.revoked_at WHERE account_id=NEW.id AND state IN ('queued','leased','retry_wait');
 UPDATE jobs SET state='uncertain',safe_error='ACCOUNT_REVOKED_IN_FLIGHT',updated_at=NEW.revoked_at WHERE account_id=NEW.id AND state='sending';
 UPDATE groups SET enabled=0 WHERE account_id=NEW.id;
 UPDATE schedules SET state='paused',version=version+1 WHERE state='active' AND id IN (SELECT schedule_id FROM schedule_targets WHERE account_id=NEW.id);
END;
CREATE TRIGGER vault_no_revoked_insert BEFORE INSERT ON vault
WHEN EXISTS(SELECT 1 FROM revoked_sessions WHERE account_id=NEW.account_id) OR EXISTS(SELECT 1 FROM accounts WHERE id=NEW.account_id AND revoked_at IS NOT NULL)
BEGIN SELECT RAISE(ABORT,'account_revoked'); END;
CREATE TRIGGER vault_no_revoked_update BEFORE UPDATE ON vault
WHEN EXISTS(SELECT 1 FROM revoked_sessions WHERE account_id=NEW.account_id) OR EXISTS(SELECT 1 FROM accounts WHERE id=NEW.account_id AND revoked_at IS NOT NULL)
BEGIN SELECT RAISE(ABORT,'account_revoked'); END;
CREATE TRIGGER group_enable_guard BEFORE UPDATE OF enabled ON groups
WHEN NEW.enabled=1 AND (NEW.permission<>'allowed' OR NEW.removed_at IS NOT NULL OR NOT EXISTS(SELECT 1 FROM accounts WHERE id=NEW.account_id AND status='mock' AND revoked_at IS NULL))
BEGIN SELECT RAISE(ABORT,'target_not_authorized'); END;
CREATE TRIGGER group_disable_pending AFTER UPDATE ON groups
WHEN OLD.enabled=1 AND (NEW.enabled=0 OR NEW.permission<>'allowed' OR NEW.removed_at IS NOT NULL)
BEGIN UPDATE jobs SET state='blocked',safe_error='TARGET_DISABLED',updated_at=CAST(strftime('%s','now') AS INTEGER) WHERE group_id=NEW.id AND state IN ('queued','leased','retry_wait'); END;
CREATE TRIGGER job_target_guard BEFORE INSERT ON jobs
WHEN NOT EXISTS(SELECT 1 FROM accounts a JOIN groups g ON g.account_id=a.id WHERE a.id=NEW.account_id AND g.id=NEW.group_id AND a.status='mock' AND a.revoked_at IS NULL AND g.enabled=1 AND g.permission='allowed' AND g.removed_at IS NULL)
BEGIN SELECT RAISE(ABORT,'target_not_authorized'); END;
-- Repair stale permissions from pre-Phase-02 revoked records without removing history.
UPDATE groups SET enabled=0 WHERE account_id IN (SELECT id FROM accounts WHERE revoked_at IS NOT NULL);
INSERT OR IGNORE INTO revoked_sessions SELECT id,revoked_at FROM accounts WHERE revoked_at IS NOT NULL;
DELETE FROM vault WHERE account_id IN (SELECT account_id FROM revoked_sessions);
-- Revoked-account schedules cannot be resumed, even via a stale client.
CREATE TRIGGER schedule_revoked_guard BEFORE UPDATE OF state ON schedules
WHEN NEW.state='active' AND EXISTS(SELECT 1 FROM schedule_targets st JOIN accounts a ON a.id=st.account_id WHERE st.schedule_id=NEW.id AND a.revoked_at IS NOT NULL)
BEGIN SELECT RAISE(ABORT,'account_revoked'); END;
UPDATE schedules SET state='paused',version=version+1 WHERE state='active' AND id IN (SELECT st.schedule_id FROM schedule_targets st JOIN accounts a ON a.id=st.account_id WHERE a.revoked_at IS NOT NULL);
