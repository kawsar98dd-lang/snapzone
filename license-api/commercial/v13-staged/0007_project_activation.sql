-- STAGED ONLY. Apply after reviewed 0001-0006, never automatically.
CREATE TABLE commercial_v2_grants (
 reference_id TEXT PRIMARY KEY NOT NULL CHECK(length(reference_id)=36),
 project_id TEXT NOT NULL,customer_id TEXT NOT NULL,license_id TEXT NOT NULL,
 digest TEXT NOT NULL UNIQUE CHECK(length(digest)=64 AND digest NOT GLOB '*[^0-9a-f]*'),
 revision INTEGER NOT NULL CHECK(revision>=1),
 issued_at INTEGER NOT NULL CHECK(issued_at>0),
 expires_at INTEGER NOT NULL CHECK(expires_at>issued_at AND expires_at-issued_at<=900),
 FOREIGN KEY(project_id,customer_id,license_id) REFERENCES commercial_project_customers(project_id,customer_id,license_id)
);
CREATE TRIGGER commercial_v2_grant_guard BEFORE INSERT ON commercial_v2_grants
WHEN NOT EXISTS(SELECT 1 FROM commercial_project_customer_summary q WHERE q.project_id=NEW.project_id AND q.customer_id=NEW.customer_id AND q.license_id=NEW.license_id AND q.license_state='active' AND q.revision=NEW.revision AND q.expires_at>=NEW.expires_at)
 OR EXISTS(SELECT 1 FROM commercial_devices d WHERE d.customer_id=NEW.customer_id AND d.license_id=NEW.license_id AND d.revoked_at IS NULL)
 OR EXISTS(SELECT 1 FROM commercial_v2_grants g JOIN commercial_project_activation_tracking t USING(reference_id) WHERE g.project_id=NEW.project_id AND g.customer_id=NEW.customer_id AND g.license_id=NEW.license_id AND g.revision=NEW.revision AND t.redeemed_at IS NULL AND t.revoked_at IS NULL AND t.expires_at>NEW.issued_at)
BEGIN SELECT RAISE(ABORT,'grant denied'); END;
CREATE TRIGGER commercial_v2_grant_apply AFTER INSERT ON commercial_v2_grants
BEGIN
 INSERT INTO commercial_project_activation_tracking VALUES(NEW.reference_id,NEW.project_id,NEW.customer_id,NEW.license_id,NEW.issued_at,NEW.expires_at,NULL,NULL);
 INSERT INTO commercial_audit VALUES(NEW.customer_id,NEW.reference_id,'activation_issued',NEW.issued_at);
END;
CREATE TRIGGER commercial_v2_grant_no_update BEFORE UPDATE ON commercial_v2_grants BEGIN SELECT RAISE(ABORT,'immutable grant'); END;
CREATE TRIGGER commercial_v2_grant_no_delete BEFORE DELETE ON commercial_v2_grants BEGIN SELECT RAISE(ABORT,'immutable grant'); END;
CREATE TABLE commercial_v2_redemptions (
 reference_id TEXT PRIMARY KEY NOT NULL REFERENCES commercial_v2_grants(reference_id),
 project_id TEXT NOT NULL,customer_id TEXT NOT NULL,license_id TEXT NOT NULL,
 device_id TEXT NOT NULL CHECK(length(device_id)=36),
 fingerprint TEXT NOT NULL CHECK(length(fingerprint)=64 AND fingerprint NOT GLOB '*[^0-9a-f]*'),
 redeemed_at INTEGER NOT NULL CHECK(redeemed_at>0),
 enroll_event TEXT NOT NULL CHECK(length(enroll_event)=36),
 redeem_event TEXT NOT NULL CHECK(length(redeem_event)=36),
 FOREIGN KEY(project_id,customer_id,license_id) REFERENCES commercial_project_customers(project_id,customer_id,license_id)
);
CREATE TRIGGER commercial_v2_redeem_guard BEFORE INSERT ON commercial_v2_redemptions
WHEN NOT EXISTS(SELECT 1 FROM commercial_v2_grants g JOIN commercial_project_activation_tracking t USING(reference_id)
 JOIN commercial_project_customer_summary q ON q.project_id=g.project_id AND q.customer_id=g.customer_id AND q.license_id=g.license_id
 WHERE g.reference_id=NEW.reference_id AND g.project_id=NEW.project_id AND g.customer_id=NEW.customer_id AND g.license_id=NEW.license_id
 AND t.redeemed_at IS NULL AND t.revoked_at IS NULL AND NEW.redeemed_at>=g.issued_at AND NEW.redeemed_at<g.expires_at
 AND q.license_state='active' AND q.revision=g.revision AND q.expires_at>NEW.redeemed_at)
 OR EXISTS(SELECT 1 FROM commercial_devices d WHERE d.customer_id=NEW.customer_id AND d.license_id=NEW.license_id AND d.revoked_at IS NULL)
BEGIN SELECT RAISE(ABORT,'redemption denied'); END;
CREATE TRIGGER commercial_v2_redeem_apply AFTER INSERT ON commercial_v2_redemptions
BEGIN
 INSERT INTO commercial_devices VALUES(NEW.customer_id,NEW.license_id,NEW.device_id,NEW.fingerprint,NEW.redeemed_at,NULL);
 UPDATE commercial_project_activation_tracking SET redeemed_at=NEW.redeemed_at WHERE reference_id=NEW.reference_id;
 INSERT INTO commercial_audit VALUES(NEW.customer_id,NEW.enroll_event,'device_enrolled',NEW.redeemed_at);
 INSERT INTO commercial_audit VALUES(NEW.customer_id,NEW.redeem_event,'activation_redeemed',NEW.redeemed_at);
END;
CREATE TRIGGER commercial_v2_redeem_no_update BEFORE UPDATE ON commercial_v2_redemptions BEGIN SELECT RAISE(ABORT,'immutable redemption'); END;
CREATE TRIGGER commercial_v2_redeem_no_delete BEFORE DELETE ON commercial_v2_redemptions BEGIN SELECT RAISE(ABORT,'immutable redemption'); END;
-- Revalidation uses live entitlements and a shared unique nonce for renew/recover.
CREATE TABLE commercial_v2_proof_receipts (
 sequence INTEGER PRIMARY KEY AUTOINCREMENT,
 project_id TEXT NOT NULL,customer_id TEXT NOT NULL,license_id TEXT NOT NULL,device_id TEXT NOT NULL,
 fingerprint TEXT NOT NULL,nonce TEXT NOT NULL CHECK(length(nonce)=43 AND nonce NOT GLOB '*[^A-Za-z0-9_-]*'),
 purpose TEXT NOT NULL CHECK(purpose IN ('renew','recover')),
 revision INTEGER NOT NULL,account_limit INTEGER NOT NULL,feature_mask INTEGER NOT NULL,
 issued_at INTEGER NOT NULL,expires_at INTEGER NOT NULL CHECK(expires_at>issued_at AND expires_at-issued_at<=300),
 UNIQUE(project_id,customer_id,license_id,device_id,nonce),
 FOREIGN KEY(project_id,customer_id,license_id) REFERENCES commercial_project_customers(project_id,customer_id,license_id),
 FOREIGN KEY(customer_id,license_id,device_id) REFERENCES commercial_devices(customer_id,license_id,device_id)
);
CREATE TRIGGER commercial_v2_proof_guard BEFORE INSERT ON commercial_v2_proof_receipts
WHEN NOT EXISTS(SELECT 1 FROM commercial_project_customer_summary q JOIN commercial_devices d ON d.customer_id=q.customer_id AND d.license_id=q.license_id
 WHERE q.project_id=NEW.project_id AND q.customer_id=NEW.customer_id AND q.license_id=NEW.license_id AND d.device_id=NEW.device_id
 AND d.key_fingerprint=NEW.fingerprint AND d.revoked_at IS NULL AND q.license_state='active'
 AND q.revision=NEW.revision AND q.account_limit=NEW.account_limit AND q.feature_mask=NEW.feature_mask AND q.expires_at>=NEW.expires_at)
BEGIN SELECT RAISE(ABORT,'proof denied'); END;
CREATE TRIGGER commercial_v2_proof_no_update BEFORE UPDATE ON commercial_v2_proof_receipts BEGIN SELECT RAISE(ABORT,'immutable proof'); END;
-- Old grant revision and existing lease become stale when project status changes.
CREATE TRIGGER commercial_v2_project_revision AFTER UPDATE OF status ON commercial_projects WHEN NEW.status<>OLD.status
BEGIN UPDATE commercial_licenses SET revision=revision+1 WHERE customer_id IN (SELECT customer_id FROM commercial_project_customers WHERE project_id=NEW.project_id); END;
CREATE TABLE commercial_project_registration_audit (
 project_id TEXT PRIMARY KEY REFERENCES commercial_projects(project_id),created_at INTEGER NOT NULL
);
CREATE TRIGGER commercial_project_registration_record AFTER INSERT ON commercial_projects
BEGIN INSERT INTO commercial_project_registration_audit VALUES(NEW.project_id,NEW.created_at); END;
CREATE TRIGGER commercial_project_registration_no_update BEFORE UPDATE ON commercial_project_registration_audit BEGIN SELECT RAISE(ABORT,'immutable audit'); END;
CREATE TRIGGER commercial_project_registration_no_delete BEFORE DELETE ON commercial_project_registration_audit BEGIN SELECT RAISE(ABORT,'immutable audit'); END;
