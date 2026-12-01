-- Additive: no account conversion, no credentials or session storage. Bot identity remains separate.
DROP TRIGGER group_enable_guard;
CREATE TRIGGER group_enable_guard BEFORE UPDATE OF enabled ON groups
WHEN NEW.enabled=1 AND (NEW.permission<>'allowed' OR NEW.removed_at IS NOT NULL OR NOT EXISTS(SELECT 1 FROM accounts WHERE id=NEW.account_id AND status IN ('mock','bot') AND revoked_at IS NULL))
BEGIN SELECT RAISE(ABORT,'target_not_authorized'); END;
DROP TRIGGER job_target_guard;
CREATE TRIGGER job_target_guard BEFORE INSERT ON jobs
WHEN NOT EXISTS(SELECT 1 FROM accounts a JOIN groups g ON g.account_id=a.id WHERE a.id=NEW.account_id AND g.id=NEW.group_id AND a.status IN ('mock','bot') AND a.revoked_at IS NULL AND g.enabled=1 AND g.permission='allowed' AND g.removed_at IS NULL)
BEGIN SELECT RAISE(ABORT,'target_not_authorized'); END;
DROP TRIGGER schedule_target_guard;
CREATE TRIGGER schedule_target_guard BEFORE INSERT ON schedule_targets
WHEN NOT EXISTS(SELECT 1 FROM accounts a JOIN groups g ON g.account_id=a.id WHERE a.id=NEW.account_id AND g.id=NEW.group_id AND a.status IN ('mock','bot') AND a.revoked_at IS NULL AND g.enabled=1 AND g.permission='allowed' AND g.removed_at IS NULL)
BEGIN SELECT RAISE(ABORT,'target_not_authorized'); END;
CREATE INDEX job_attempts_recent ON job_attempts(started_at,job_id);
ALTER TABLE jobs ADD COLUMN delivery_message_id TEXT;
CREATE TRIGGER pilot_attempt_receipt AFTER UPDATE OF state ON jobs
WHEN NEW.state='sent' AND NEW.delivery_message_id IS NOT NULL
BEGIN UPDATE job_attempts SET telegram_message_id=NEW.delivery_message_id WHERE id=NEW.attempt_id; END;
ALTER TABLE jobs ADD COLUMN delivery_retry_seconds INTEGER NOT NULL DEFAULT 0;
CREATE TRIGGER pilot_attempt_cooldown AFTER UPDATE OF state ON jobs
WHEN OLD.state='sending' AND NEW.state<>'sending' AND NEW.delivery_retry_seconds>0
BEGIN UPDATE accounts SET flood_until=MAX(flood_until,NEW.updated_at+NEW.delivery_retry_seconds) WHERE id=NEW.account_id; END;
ALTER TABLE jobs ADD COLUMN delivery_authorized_at INTEGER;
