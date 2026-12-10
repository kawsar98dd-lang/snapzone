-- Apply only to the new commercial database, after 0001 and 0002.
-- A grant is a server-generated high-entropy code digest, never plaintext.
CREATE TABLE commercial_activation_grants (
  code_digest TEXT PRIMARY KEY NOT NULL CHECK(length(code_digest)=64 AND code_digest NOT GLOB '*[^0-9a-f]*'),
  customer_id TEXT NOT NULL,
  license_id TEXT NOT NULL,
  entitlement_revision INTEGER NOT NULL CHECK(entitlement_revision>=1),
  created_at INTEGER NOT NULL CHECK(created_at>0),
  expires_at INTEGER NOT NULL CHECK(expires_at>created_at AND expires_at-created_at<=900),
  event_id TEXT NOT NULL CHECK(length(event_id)=36),
  FOREIGN KEY(customer_id,license_id) REFERENCES commercial_licenses(customer_id,license_id)
);
CREATE TRIGGER commercial_grant_eligible BEFORE INSERT ON commercial_activation_grants
WHEN NOT EXISTS (
  SELECT 1 FROM commercial_licenses l JOIN commercial_customers c ON c.customer_id=l.customer_id
  WHERE l.customer_id=NEW.customer_id AND l.license_id=NEW.license_id
    AND l.status='active' AND c.status='active' AND l.revision=NEW.entitlement_revision
    AND l.expires_at>=NEW.expires_at
    AND NOT EXISTS (SELECT 1 FROM commercial_devices d WHERE d.customer_id=l.customer_id
        AND d.license_id=l.license_id AND d.revoked_at IS NULL)
)
BEGIN SELECT RAISE(ABORT,'ineligible grant'); END;
CREATE TRIGGER commercial_grant_created AFTER INSERT ON commercial_activation_grants
BEGIN
  INSERT INTO commercial_activation_codes(code_digest,customer_id,license_id,created_at,expires_at)
  VALUES(NEW.code_digest,NEW.customer_id,NEW.license_id,NEW.created_at,NEW.expires_at);
  INSERT INTO commercial_audit(customer_id,event_id,action,created_at)
  VALUES(NEW.customer_id,NEW.event_id,'activation_issued',NEW.created_at);
END;
CREATE TABLE commercial_activation_redemptions (
  code_digest TEXT PRIMARY KEY NOT NULL REFERENCES commercial_activation_grants(code_digest),
  customer_id TEXT NOT NULL,
  license_id TEXT NOT NULL,
  device_id TEXT NOT NULL CHECK(length(device_id)=36),
  fingerprint TEXT NOT NULL CHECK(length(fingerprint)=64 AND fingerprint NOT GLOB '*[^0-9a-f]*'),
  redeemed_at INTEGER NOT NULL CHECK(redeemed_at>0),
  enrollment_event TEXT NOT NULL CHECK(length(enrollment_event)=36),
  redemption_event TEXT NOT NULL CHECK(length(redemption_event)=36),
  FOREIGN KEY(customer_id,license_id) REFERENCES commercial_licenses(customer_id,license_id)
);
CREATE TRIGGER commercial_redemption_eligible BEFORE INSERT ON commercial_activation_redemptions
WHEN NOT EXISTS (
  SELECT 1 FROM commercial_activation_grants g
  JOIN commercial_activation_codes a ON a.code_digest=g.code_digest
  JOIN commercial_licenses l ON l.customer_id=g.customer_id AND l.license_id=g.license_id
  JOIN commercial_customers c ON c.customer_id=l.customer_id
  WHERE g.code_digest=NEW.code_digest AND g.customer_id=NEW.customer_id AND g.license_id=NEW.license_id
    AND a.customer_id=g.customer_id AND a.license_id=g.license_id AND a.consumed_at IS NULL
    AND NEW.redeemed_at>=g.created_at AND NEW.redeemed_at<g.expires_at
    AND NEW.redeemed_at>=a.created_at AND NEW.redeemed_at<a.expires_at
    AND c.status='active' AND l.status='active' AND l.expires_at>NEW.redeemed_at
    AND l.revision=g.entitlement_revision
    AND NOT EXISTS (SELECT 1 FROM commercial_devices d
      WHERE d.customer_id=g.customer_id AND d.license_id=g.license_id
        AND (d.revoked_at IS NULL OR d.enrolled_at>=g.created_at OR d.revoked_at>=g.created_at))
)
BEGIN SELECT RAISE(ABORT,'ineligible redemption'); END;
-- Single statement, including trigger effects: failure rolls back device, code and audit together.
CREATE TRIGGER commercial_redemption_commit AFTER INSERT ON commercial_activation_redemptions
BEGIN
  INSERT INTO commercial_devices(customer_id,license_id,device_id,key_fingerprint,enrolled_at,revoked_at)
  VALUES(NEW.customer_id,NEW.license_id,NEW.device_id,NEW.fingerprint,NEW.redeemed_at,NULL);
  UPDATE commercial_activation_codes SET consumed_at=NEW.redeemed_at,consumed_device_id=NEW.device_id
    WHERE code_digest=NEW.code_digest;
  INSERT INTO commercial_audit(customer_id,event_id,action,created_at)
    VALUES(NEW.customer_id,NEW.enrollment_event,'device_enrolled',NEW.redeemed_at);
  INSERT INTO commercial_audit(customer_id,event_id,action,created_at)
    VALUES(NEW.customer_id,NEW.redemption_event,'activation_redeemed',NEW.redeemed_at);
END;
CREATE TRIGGER commercial_grant_no_update BEFORE UPDATE ON commercial_activation_grants
BEGIN SELECT RAISE(ABORT,'immutable grant'); END;
CREATE TRIGGER commercial_grant_no_delete BEFORE DELETE ON commercial_activation_grants
BEGIN SELECT RAISE(ABORT,'immutable grant'); END;
CREATE TRIGGER commercial_redemption_no_update BEFORE UPDATE ON commercial_activation_redemptions
BEGIN SELECT RAISE(ABORT,'immutable redemption'); END;
CREATE TRIGGER commercial_redemption_no_delete BEFORE DELETE ON commercial_activation_redemptions
BEGIN SELECT RAISE(ABORT,'immutable redemption'); END;
