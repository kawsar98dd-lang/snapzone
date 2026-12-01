-- Atomically quarantine failed delivery when the provider or worker requires it.
ALTER TABLE jobs ADD COLUMN delivery_disable_target INTEGER NOT NULL DEFAULT 0 CHECK(delivery_disable_target IN (0,1));
CREATE TRIGGER pilot_receipt_disable_target AFTER UPDATE OF state ON jobs
WHEN OLD.state='sending' AND NEW.state IN ('failed','uncertain') AND NEW.delivery_disable_target=1
 AND EXISTS(SELECT 1 FROM accounts WHERE id=NEW.account_id AND status='bot' AND revoked_at IS NULL)
BEGIN
 UPDATE groups SET enabled=0,permission='denied' WHERE id=NEW.group_id AND account_id=NEW.account_id;
END;
