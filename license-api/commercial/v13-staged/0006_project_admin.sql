-- STAGED ONLY: after 0001-0005. No production migration.
CREATE TABLE commercial_project_status_commands (
 command_id TEXT PRIMARY KEY NOT NULL CHECK(length(command_id)=36),
 project_id TEXT NOT NULL REFERENCES commercial_projects(project_id),
 expected_status TEXT NOT NULL CHECK(expected_status IN ('active','disabled')),
 new_status TEXT NOT NULL CHECK(new_status IN ('active','disabled') AND new_status<>expected_status),
 created_at INTEGER NOT NULL CHECK(created_at>0)
);
CREATE TRIGGER commercial_project_status_guard BEFORE INSERT ON commercial_project_status_commands
WHEN NOT EXISTS(SELECT 1 FROM commercial_projects p WHERE p.project_id=NEW.project_id AND p.status=NEW.expected_status)
BEGIN SELECT RAISE(ABORT,'stale project status'); END;
CREATE TRIGGER commercial_project_status_apply AFTER INSERT ON commercial_project_status_commands
BEGIN UPDATE commercial_projects SET status=NEW.new_status WHERE project_id=NEW.project_id; END;
CREATE TRIGGER commercial_project_status_no_update BEFORE UPDATE ON commercial_project_status_commands
BEGIN SELECT RAISE(ABORT,'immutable receipt'); END;
CREATE TRIGGER commercial_project_status_no_delete BEFORE DELETE ON commercial_project_status_commands
BEGIN SELECT RAISE(ABORT,'immutable receipt'); END;
-- Metadata-only contract for V13.3. No code/digest or credential in this table.
-- Do not create records before the actual V2 grant is issued atomically with metadata.
CREATE TABLE commercial_project_activation_tracking (
 reference_id TEXT PRIMARY KEY NOT NULL CHECK(length(reference_id)=36),
 project_id TEXT NOT NULL,
 customer_id TEXT NOT NULL,
 license_id TEXT NOT NULL,
 issued_at INTEGER NOT NULL CHECK(issued_at>0),
 expires_at INTEGER NOT NULL CHECK(expires_at>issued_at AND expires_at-issued_at<=900),
 redeemed_at INTEGER CHECK(redeemed_at IS NULL OR (redeemed_at>=issued_at AND redeemed_at<expires_at)),
 revoked_at INTEGER CHECK(revoked_at IS NULL OR revoked_at>=issued_at),
 CHECK(redeemed_at IS NULL OR revoked_at IS NULL),
 FOREIGN KEY(project_id,customer_id,license_id) REFERENCES commercial_project_customers(project_id,customer_id,license_id)
);
CREATE INDEX commercial_tracking_project ON commercial_project_activation_tracking(project_id,reference_id);
CREATE TRIGGER commercial_tracking_guard BEFORE UPDATE ON commercial_project_activation_tracking
WHEN NEW.reference_id<>OLD.reference_id OR NEW.project_id<>OLD.project_id OR NEW.customer_id<>OLD.customer_id OR NEW.license_id<>OLD.license_id OR NEW.issued_at<>OLD.issued_at OR NEW.expires_at<>OLD.expires_at OR OLD.redeemed_at IS NOT NULL OR OLD.revoked_at IS NOT NULL
BEGIN SELECT RAISE(ABORT,'immutable activation metadata'); END;
CREATE TRIGGER commercial_tracking_no_delete BEFORE DELETE ON commercial_project_activation_tracking
BEGIN SELECT RAISE(ABORT,'immutable activation metadata'); END;
