-- Separate owner personal identity. No stored credentials or account conversion.
DROP TRIGGER group_enable_guard;
CREATE TRIGGER group_enable_guard BEFORE UPDATE OF enabled ON groups
WHEN NEW.enabled=1 AND (NEW.permission<>'allowed' OR NEW.removed_at IS NOT NULL OR NOT EXISTS(SELECT 1 FROM accounts WHERE id=NEW.account_id AND status IN ('mock','bot','owner_personal') AND revoked_at IS NULL))
BEGIN SELECT RAISE(ABORT,'target_not_authorized'); END;
DROP TRIGGER job_target_guard;
CREATE TRIGGER job_target_guard BEFORE INSERT ON jobs
WHEN NOT EXISTS(SELECT 1 FROM accounts a JOIN groups g ON g.account_id=a.id WHERE a.id=NEW.account_id AND g.id=NEW.group_id AND a.status IN ('mock','bot','owner_personal') AND a.revoked_at IS NULL AND g.enabled=1 AND g.permission='allowed' AND g.removed_at IS NULL)
BEGIN SELECT RAISE(ABORT,'target_not_authorized'); END;
DROP TRIGGER schedule_target_guard;
CREATE TRIGGER schedule_target_guard BEFORE INSERT ON schedule_targets
WHEN NOT EXISTS(SELECT 1 FROM accounts a JOIN groups g ON g.account_id=a.id WHERE a.id=NEW.account_id AND g.id=NEW.group_id AND a.status IN ('mock','bot','owner_personal') AND a.revoked_at IS NULL AND g.enabled=1 AND g.permission='allowed' AND g.removed_at IS NULL)
BEGIN SELECT RAISE(ABORT,'target_not_authorized'); END;

CREATE UNIQUE INDEX one_active_owner_personal ON accounts(status) WHERE status='owner_personal' AND revoked_at IS NULL;
DROP TRIGGER pilot_receipt_disable_target;
CREATE TRIGGER pilot_receipt_disable_target AFTER UPDATE OF state ON jobs
WHEN OLD.state='sending' AND NEW.state IN ('failed','uncertain') AND NEW.delivery_disable_target=1
 AND EXISTS(SELECT 1 FROM accounts WHERE id=NEW.account_id AND status IN ('bot','owner_personal') AND revoked_at IS NULL)
BEGIN UPDATE groups SET enabled=0,permission='denied' WHERE id=NEW.group_id AND account_id=NEW.account_id; END;
