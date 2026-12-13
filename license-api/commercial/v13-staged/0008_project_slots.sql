-- STAGED ONLY, after 0001-0007. Slot lifecycle receipts are retained.
CREATE TABLE commercial_v2_slot_commands (
 sequence INTEGER PRIMARY KEY AUTOINCREMENT,
 project_id TEXT NOT NULL, customer_id TEXT NOT NULL, license_id TEXT NOT NULL,
 device_id TEXT NOT NULL, fingerprint TEXT NOT NULL,
 nonce TEXT NOT NULL CHECK(length(nonce)=43 AND nonce NOT GLOB '*[^A-Za-z0-9_-]*'),
 action TEXT NOT NULL CHECK(action IN ('allocate','check','release-request','list')),
 slot_id TEXT NOT NULL CHECK((action='list' AND slot_id='-') OR (action<>'list' AND length(slot_id)=36)),
 created_at INTEGER NOT NULL CHECK(created_at>0),
 UNIQUE(project_id,customer_id,license_id,device_id,nonce),
 FOREIGN KEY(project_id,customer_id,license_id) REFERENCES commercial_project_customers(project_id,customer_id,license_id),
 FOREIGN KEY(customer_id,license_id,device_id) REFERENCES commercial_devices(customer_id,license_id,device_id)
);
CREATE UNIQUE INDEX commercial_v2_slot_allocate_once ON commercial_v2_slot_commands(project_id,customer_id,license_id,slot_id) WHERE action='allocate';
CREATE TRIGGER commercial_v2_slot_command_guard BEFORE INSERT ON commercial_v2_slot_commands
WHEN NOT EXISTS(SELECT 1 FROM commercial_project_customer_summary q JOIN commercial_devices d ON d.customer_id=q.customer_id AND d.license_id=q.license_id
 WHERE q.project_id=NEW.project_id AND q.customer_id=NEW.customer_id AND q.license_id=NEW.license_id
 AND d.device_id=NEW.device_id AND d.key_fingerprint=NEW.fingerprint AND d.revoked_at IS NULL
 AND q.license_state='active' AND q.expires_at>NEW.created_at)
 OR (NEW.action='check' AND NOT EXISTS(SELECT 1 FROM commercial_project_authorized_slots s WHERE s.project_id=NEW.project_id AND s.customer_id=NEW.customer_id AND s.license_id=NEW.license_id AND s.device_id=NEW.device_id AND s.slot_id=NEW.slot_id))
 OR (NEW.action='release-request' AND NOT EXISTS(SELECT 1 FROM commercial_project_slots s WHERE s.project_id=NEW.project_id AND s.customer_id=NEW.customer_id AND s.license_id=NEW.license_id AND s.device_id=NEW.device_id AND s.slot_id=NEW.slot_id))
BEGIN SELECT RAISE(ABORT,'slot command denied'); END;
CREATE TRIGGER commercial_v2_slot_allocate AFTER INSERT ON commercial_v2_slot_commands WHEN NEW.action='allocate'
BEGIN INSERT INTO commercial_project_slots VALUES(NEW.project_id,NEW.customer_id,NEW.license_id,NEW.device_id,NEW.slot_id); END;
CREATE TRIGGER commercial_v2_slot_command_no_update BEFORE UPDATE ON commercial_v2_slot_commands BEGIN SELECT RAISE(ABORT,'immutable slot command'); END;
CREATE TABLE commercial_v2_slot_releases (
 command_id TEXT PRIMARY KEY NOT NULL CHECK(length(command_id)=36),
 project_id TEXT NOT NULL, customer_id TEXT NOT NULL, license_id TEXT NOT NULL, device_id TEXT NOT NULL, slot_id TEXT NOT NULL,
 created_at INTEGER NOT NULL CHECK(created_at>0),
 UNIQUE(project_id,customer_id,license_id,slot_id),
 FOREIGN KEY(project_id,customer_id,license_id) REFERENCES commercial_project_customers(project_id,customer_id,license_id)
);
CREATE TRIGGER commercial_v2_slot_release_guard BEFORE INSERT ON commercial_v2_slot_releases
WHEN NOT EXISTS(SELECT 1 FROM commercial_project_slots s WHERE s.project_id=NEW.project_id AND s.customer_id=NEW.customer_id AND s.license_id=NEW.license_id AND s.device_id=NEW.device_id AND s.slot_id=NEW.slot_id)
BEGIN SELECT RAISE(ABORT,'slot release denied'); END;
CREATE TRIGGER commercial_v2_slot_release_apply AFTER INSERT ON commercial_v2_slot_releases
BEGIN DELETE FROM commercial_project_slots WHERE project_id=NEW.project_id AND customer_id=NEW.customer_id AND license_id=NEW.license_id AND device_id=NEW.device_id AND slot_id=NEW.slot_id; END;
CREATE TRIGGER commercial_v2_slot_release_no_update BEFORE UPDATE ON commercial_v2_slot_releases BEGIN SELECT RAISE(ABORT,'immutable release'); END;
CREATE TRIGGER commercial_v2_slot_release_no_delete BEFORE DELETE ON commercial_v2_slot_releases BEGIN SELECT RAISE(ABORT,'immutable release'); END;
-- Pending release immediately blocks online authorization; it still consumes quota.
CREATE VIEW commercial_v2_usable_slots AS
SELECT s.* FROM commercial_project_authorized_slots s WHERE NOT EXISTS(SELECT 1 FROM commercial_v2_slot_commands c WHERE c.project_id=s.project_id AND c.customer_id=s.customer_id AND c.license_id=s.license_id AND c.slot_id=s.slot_id AND c.action='release-request');
CREATE TRIGGER commercial_v2_slot_pending_guard BEFORE INSERT ON commercial_v2_slot_commands
WHEN NEW.action='check' AND NOT EXISTS(SELECT 1 FROM commercial_v2_usable_slots s WHERE s.project_id=NEW.project_id AND s.customer_id=NEW.customer_id AND s.license_id=NEW.license_id AND s.device_id=NEW.device_id AND s.slot_id=NEW.slot_id)
BEGIN SELECT RAISE(ABORT,'slot unavailable'); END;
-- Do not prune allocation/release-request receipts or release tombstones.
CREATE INDEX commercial_v2_slot_cleanup ON commercial_v2_slot_commands(action,created_at);
CREATE INDEX commercial_v2_proof_cleanup ON commercial_v2_proof_receipts(issued_at);
CREATE TRIGGER commercial_v2_slot_command_delete_guard BEFORE DELETE ON commercial_v2_slot_commands
WHEN OLD.action IN ('allocate','release-request') OR OLD.created_at>=unixepoch()-86400
BEGIN SELECT RAISE(ABORT,'retention guard'); END;
CREATE TRIGGER commercial_v2_proof_delete_guard BEFORE DELETE ON commercial_v2_proof_receipts
WHEN OLD.issued_at>=unixepoch()-86400
BEGIN SELECT RAISE(ABORT,'retention guard'); END;
