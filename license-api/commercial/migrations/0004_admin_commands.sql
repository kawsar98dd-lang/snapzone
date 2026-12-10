-- New commercial database only. Apply after 0001–0003.
-- Trusted internal admin command receipt; no public access to this table.
CREATE TABLE commercial_admin_commands (
  command_id TEXT PRIMARY KEY NOT NULL CHECK(length(command_id)=36),
  customer_id TEXT NOT NULL CHECK(length(customer_id)=36),
  license_id TEXT NOT NULL CHECK(length(license_id)=36),
  action TEXT NOT NULL CHECK(action IN ('create','package','renew','suspend','resume','revoke','device_revoke')),
  expected_revision INTEGER,
  account_limit INTEGER,
  feature_mask INTEGER,
  expires_at INTEGER,
  device_id TEXT,
  label TEXT,
  created_at INTEGER NOT NULL CHECK(created_at>0 AND created_at<=9007199254740991),
  second_event_id TEXT,
  CHECK((action='create' AND expected_revision IS NULL AND label IS NOT NULL AND length(label) BETWEEN 1 AND 120
    AND second_event_id IS NOT NULL AND length(second_event_id)=36 AND second_event_id<>command_id)
    OR (action<>'create' AND expected_revision IS NOT NULL AND expected_revision BETWEEN 1 AND 9007199254740990
    AND label IS NULL AND second_event_id IS NULL)),
  CHECK((action IN ('create','package') AND account_limit IS NOT NULL AND account_limit IN (5,10,15,20,30)
    AND feature_mask IS NOT NULL AND feature_mask BETWEEN 0 AND 31)
    OR (action NOT IN ('create','package') AND account_limit IS NULL AND feature_mask IS NULL)),
  CHECK((action IN ('create','renew') AND expires_at IS NOT NULL AND expires_at>created_at AND expires_at<=9007199254740991)
    OR (action NOT IN ('create','renew') AND expires_at IS NULL)),
  CHECK((action='device_revoke' AND device_id IS NOT NULL AND length(device_id)=36)
    OR (action<>'device_revoke' AND device_id IS NULL))
);
CREATE TRIGGER commercial_admin_guard BEFORE INSERT ON commercial_admin_commands
WHEN NEW.action<>'create' AND NOT EXISTS (
  SELECT 1 FROM commercial_licenses l JOIN commercial_customers c ON c.customer_id=l.customer_id
  WHERE l.customer_id=NEW.customer_id AND l.license_id=NEW.license_id
    AND l.revision=NEW.expected_revision AND NEW.created_at>=l.created_at
    AND (l.status<>'revoked' OR NEW.action='device_revoke')
    AND (NEW.action<>'renew' OR NEW.expires_at>l.expires_at)
    AND (NEW.action<>'package' OR NEW.account_limit<>l.account_limit OR NEW.feature_mask<>l.feature_mask)
    AND (NEW.action<>'suspend' OR c.status='active')
    AND (NEW.action<>'resume' OR c.status='suspended')
    AND (NEW.action<>'device_revoke' OR EXISTS (
      SELECT 1 FROM commercial_devices d WHERE d.customer_id=l.customer_id AND d.license_id=l.license_id
        AND d.device_id=NEW.device_id AND d.revoked_at IS NULL AND d.enrolled_at<=NEW.created_at
    ))
)
BEGIN SELECT RAISE(ABORT,'stale or ineligible admin command'); END;
CREATE TRIGGER commercial_admin_create AFTER INSERT ON commercial_admin_commands WHEN NEW.action='create'
BEGIN
  INSERT INTO commercial_customers(customer_id,label,status,created_at)
    VALUES(NEW.customer_id,NEW.label,'active',NEW.created_at);
  INSERT INTO commercial_licenses(customer_id,license_id,account_limit,feature_mask,status,revision,created_at,expires_at)
    VALUES(NEW.customer_id,NEW.license_id,NEW.account_limit,NEW.feature_mask,'active',1,NEW.created_at,NEW.expires_at);
  INSERT INTO commercial_audit(customer_id,event_id,action,created_at)
    VALUES(NEW.customer_id,NEW.command_id,'customer_created',NEW.created_at);
  INSERT INTO commercial_audit(customer_id,event_id,action,created_at)
    VALUES(NEW.customer_id,NEW.second_event_id,'license_issued',NEW.created_at);
END;
CREATE TRIGGER commercial_admin_mutate AFTER INSERT ON commercial_admin_commands WHEN NEW.action<>'create'
BEGIN
  UPDATE commercial_customers SET status=CASE NEW.action WHEN 'suspend' THEN 'suspended' WHEN 'resume' THEN 'active' ELSE status END
    WHERE customer_id=NEW.customer_id AND NEW.action IN ('suspend','resume');
  UPDATE commercial_devices SET revoked_at=NEW.created_at
    WHERE customer_id=NEW.customer_id AND license_id=NEW.license_id AND device_id=NEW.device_id AND NEW.action='device_revoke';
  UPDATE commercial_licenses SET
    revision=revision+1,
    account_limit=CASE WHEN NEW.action='package' THEN NEW.account_limit ELSE account_limit END,
    feature_mask=CASE WHEN NEW.action='package' THEN NEW.feature_mask ELSE feature_mask END,
    expires_at=CASE WHEN NEW.action='renew' THEN NEW.expires_at ELSE expires_at END,
    status=CASE WHEN NEW.action='revoke' THEN 'revoked' ELSE status END
    WHERE customer_id=NEW.customer_id AND license_id=NEW.license_id;
  INSERT INTO commercial_audit(customer_id,event_id,action,created_at)
    VALUES(NEW.customer_id,NEW.command_id,CASE NEW.action
      WHEN 'suspend' THEN 'customer_suspended' WHEN 'resume' THEN 'customer_resumed'
      WHEN 'revoke' THEN 'license_revoked' WHEN 'device_revoke' THEN 'device_revoked'
      ELSE 'license_changed' END,NEW.created_at);
END;
CREATE TRIGGER commercial_admin_no_update BEFORE UPDATE ON commercial_admin_commands
BEGIN SELECT RAISE(ABORT,'immutable command receipt'); END;
CREATE TRIGGER commercial_admin_no_delete BEFORE DELETE ON commercial_admin_commands
BEGIN SELECT RAISE(ABORT,'immutable command receipt'); END;
CREATE TRIGGER commercial_audit_no_update BEFORE UPDATE ON commercial_audit
BEGIN SELECT RAISE(ABORT,'immutable audit'); END;
CREATE TRIGGER commercial_audit_no_delete BEFORE DELETE ON commercial_audit
BEGIN SELECT RAISE(ABORT,'immutable audit'); END;
