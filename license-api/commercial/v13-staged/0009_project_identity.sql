-- V13.9 STAGED ONLY. Apply only after reviewed 0001–0008.
-- HMAC tags are license/project scoped, never raw Telegram identifiers.
CREATE TABLE commercial_v2_slot_identities (
 project_id TEXT NOT NULL, customer_id TEXT NOT NULL, license_id TEXT NOT NULL,
 slot_id TEXT NOT NULL, device_id TEXT NOT NULL,
 identity_tag TEXT NOT NULL CHECK(length(identity_tag)=64 AND identity_tag NOT GLOB '*[^0-9a-f]*'),
 bound_at INTEGER NOT NULL CHECK(bound_at>0),
 PRIMARY KEY(project_id,customer_id,license_id,slot_id),
 UNIQUE(project_id,customer_id,license_id,identity_tag),
 FOREIGN KEY(project_id,customer_id,license_id,slot_id) REFERENCES commercial_project_slots(project_id,customer_id,license_id,slot_id) ON DELETE CASCADE,
 FOREIGN KEY(customer_id,license_id,device_id) REFERENCES commercial_devices(customer_id,license_id,device_id)
);
CREATE TRIGGER commercial_v2_identity_no_update BEFORE UPDATE ON commercial_v2_slot_identities
BEGIN SELECT RAISE(ABORT,'immutable account binding'); END;
CREATE TABLE commercial_v2_identity_receipts (
 sequence INTEGER PRIMARY KEY AUTOINCREMENT,
 project_id TEXT NOT NULL, customer_id TEXT NOT NULL, license_id TEXT NOT NULL,
 device_id TEXT NOT NULL, slot_id TEXT NOT NULL, fingerprint TEXT NOT NULL,
 nonce TEXT NOT NULL CHECK(length(nonce)=43 AND nonce NOT GLOB '*[^A-Za-z0-9_-]*'),
 action TEXT NOT NULL CHECK(action IN ('bind','check')),
 identity_tag TEXT NOT NULL CHECK(length(identity_tag)=64 AND identity_tag NOT GLOB '*[^0-9a-f]*'),
 revision INTEGER NOT NULL CHECK(revision>0), feature_mask INTEGER NOT NULL CHECK(feature_mask BETWEEN 0 AND 31),
 created_at INTEGER NOT NULL CHECK(created_at>0),
 UNIQUE(project_id,customer_id,license_id,device_id,nonce),
 FOREIGN KEY(project_id,customer_id,license_id) REFERENCES commercial_project_customers(project_id,customer_id,license_id),
 FOREIGN KEY(customer_id,license_id,device_id) REFERENCES commercial_devices(customer_id,license_id,device_id)
);
CREATE TRIGGER commercial_v2_identity_guard BEFORE INSERT ON commercial_v2_identity_receipts
WHEN NOT EXISTS(
 SELECT 1 FROM commercial_v2_usable_slots s JOIN commercial_devices d
 ON d.customer_id=s.customer_id AND d.license_id=s.license_id AND d.device_id=s.device_id
 WHERE s.project_id=NEW.project_id AND s.customer_id=NEW.customer_id AND s.license_id=NEW.license_id
 AND s.slot_id=NEW.slot_id AND s.device_id=NEW.device_id AND d.key_fingerprint=NEW.fingerprint
 AND s.revision=NEW.revision AND s.feature_mask=NEW.feature_mask AND s.expires_at>NEW.created_at
) OR EXISTS(
 SELECT 1 FROM commercial_v2_slot_identities i WHERE i.project_id=NEW.project_id AND i.customer_id=NEW.customer_id AND i.license_id=NEW.license_id
 AND ((i.slot_id=NEW.slot_id AND (i.identity_tag<>NEW.identity_tag OR i.device_id<>NEW.device_id)) OR (i.identity_tag=NEW.identity_tag AND i.slot_id<>NEW.slot_id))
) OR (NEW.action='check' AND NOT EXISTS(
 SELECT 1 FROM commercial_v2_slot_identities i WHERE i.project_id=NEW.project_id AND i.customer_id=NEW.customer_id AND i.license_id=NEW.license_id
 AND i.slot_id=NEW.slot_id AND i.device_id=NEW.device_id AND i.identity_tag=NEW.identity_tag
))
BEGIN SELECT RAISE(ABORT,'identity authorization denied'); END;
CREATE TRIGGER commercial_v2_identity_bind AFTER INSERT ON commercial_v2_identity_receipts WHEN NEW.action='bind'
BEGIN
 INSERT INTO commercial_v2_slot_identities(project_id,customer_id,license_id,slot_id,device_id,identity_tag,bound_at)
 SELECT NEW.project_id,NEW.customer_id,NEW.license_id,NEW.slot_id,NEW.device_id,NEW.identity_tag,NEW.created_at
 WHERE NOT EXISTS(SELECT 1 FROM commercial_v2_slot_identities i WHERE i.project_id=NEW.project_id AND i.customer_id=NEW.customer_id AND i.license_id=NEW.license_id AND i.slot_id=NEW.slot_id);
END;
CREATE TRIGGER commercial_v2_identity_receipt_no_update BEFORE UPDATE ON commercial_v2_identity_receipts
BEGIN SELECT RAISE(ABORT,'immutable receipt'); END;
CREATE TRIGGER commercial_v2_identity_receipt_retention BEFORE DELETE ON commercial_v2_identity_receipts WHEN OLD.created_at>=unixepoch()-86400
BEGIN SELECT RAISE(ABORT,'retention guard'); END;
CREATE INDEX commercial_v2_identity_receipt_cleanup ON commercial_v2_identity_receipts(created_at);
