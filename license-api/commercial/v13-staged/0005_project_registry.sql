-- V13.1 STAGED ONLY; replaces unapplied V13.0 draft. Apply after 0001-0004.
CREATE TABLE commercial_projects (
 project_id TEXT PRIMARY KEY NOT NULL CHECK(length(project_id) BETWEEN 1 AND 64 AND project_id NOT GLOB '*[^a-z0-9_-]*'),
 label TEXT NOT NULL CHECK(length(label) BETWEEN 1 AND 120),
 gmail_label TEXT NOT NULL CHECK(length(gmail_label) BETWEEN 1 AND 254),
 github_repo TEXT NOT NULL CHECK(length(github_repo) BETWEEN 3 AND 200),
 operational_origin TEXT NOT NULL CHECK(length(operational_origin) BETWEEN 9 AND 253),
 hosting_label TEXT NOT NULL CHECK(length(hosting_label) BETWEEN 1 AND 120),
 status TEXT NOT NULL DEFAULT 'disabled' CHECK(status IN ('active','disabled')),
 created_at INTEGER NOT NULL CHECK(created_at>0)
);
-- One distinct customer/license record belongs to exactly one project.
-- Existing unassigned V1 identities remain legacy; do not auto-assign them.
CREATE TABLE commercial_project_customers (
 customer_id TEXT PRIMARY KEY NOT NULL,
 license_id TEXT NOT NULL UNIQUE,
 project_id TEXT NOT NULL REFERENCES commercial_projects(project_id),
 FOREIGN KEY(customer_id,license_id) REFERENCES commercial_licenses(customer_id,license_id),
 UNIQUE(project_id,customer_id,license_id)
);
CREATE INDEX commercial_project_customers_by_project ON commercial_project_customers(project_id,customer_id);
CREATE TRIGGER commercial_project_customer_no_update BEFORE UPDATE ON commercial_project_customers
BEGIN SELECT RAISE(ABORT,'project membership immutable'); END;
CREATE TRIGGER commercial_project_customer_no_delete BEFORE DELETE ON commercial_project_customers
BEGIN SELECT RAISE(ABORT,'project membership immutable'); END;
CREATE TABLE commercial_project_customer_commands (
 command_id TEXT PRIMARY KEY NOT NULL CHECK(length(command_id)=36),
 project_id TEXT NOT NULL REFERENCES commercial_projects(project_id),
 customer_id TEXT NOT NULL UNIQUE CHECK(length(customer_id)=36),
 license_id TEXT NOT NULL UNIQUE CHECK(length(license_id)=36),
 label TEXT NOT NULL CHECK(length(label) BETWEEN 1 AND 120),
 account_limit INTEGER NOT NULL CHECK(account_limit IN (5,10,15,20,30)),
 feature_mask INTEGER NOT NULL CHECK(feature_mask BETWEEN 0 AND 31),
 created_at INTEGER NOT NULL CHECK(created_at>0),
 expires_at INTEGER NOT NULL CHECK(expires_at>created_at),
 second_event_id TEXT NOT NULL CHECK(length(second_event_id)=36)
);
CREATE TRIGGER commercial_project_customer_create AFTER INSERT ON commercial_project_customer_commands
BEGIN
 INSERT INTO commercial_admin_commands(command_id,customer_id,license_id,action,expected_revision,account_limit,feature_mask,expires_at,device_id,label,created_at,second_event_id)
 VALUES(NEW.command_id,NEW.customer_id,NEW.license_id,'create',NULL,NEW.account_limit,NEW.feature_mask,NEW.expires_at,NULL,NEW.label,NEW.created_at,NEW.second_event_id);
 INSERT INTO commercial_project_customers VALUES(NEW.customer_id,NEW.license_id,NEW.project_id);
END;
CREATE TRIGGER commercial_project_command_no_update BEFORE UPDATE ON commercial_project_customer_commands
BEGIN SELECT RAISE(ABORT,'immutable command'); END;
CREATE TRIGGER commercial_project_command_no_delete BEFORE DELETE ON commercial_project_customer_commands
BEGIN SELECT RAISE(ABORT,'immutable command'); END;
-- V1 must not issue/redeem an unscoped grant or lease for a scoped identity.
-- Future V2 uses its own scoped, signed proof and receipts; no bypass switch.
CREATE TRIGGER commercial_project_block_v1_grant BEFORE INSERT ON commercial_activation_grants
WHEN EXISTS(SELECT 1 FROM commercial_project_customers WHERE customer_id=NEW.customer_id)
BEGIN SELECT RAISE(ABORT,'project-scoped activation required'); END;
CREATE TRIGGER commercial_project_block_v1_redemption BEFORE INSERT ON commercial_activation_redemptions
WHEN EXISTS(SELECT 1 FROM commercial_project_customers WHERE customer_id=NEW.customer_id)
BEGIN SELECT RAISE(ABORT,'project-scoped activation required'); END;
CREATE TRIGGER commercial_project_block_v1_lease BEFORE INSERT ON commercial_lease_issuances
WHEN EXISTS(SELECT 1 FROM commercial_project_customers WHERE customer_id=NEW.customer_id)
BEGIN SELECT RAISE(ABORT,'project-scoped lease required'); END;
CREATE TABLE commercial_project_slots (
 project_id TEXT NOT NULL,
 customer_id TEXT NOT NULL,
 license_id TEXT NOT NULL,
 device_id TEXT NOT NULL,
 slot_id TEXT NOT NULL CHECK(length(slot_id)=36),
 PRIMARY KEY(project_id,customer_id,license_id,slot_id),
 FOREIGN KEY(project_id,customer_id,license_id) REFERENCES commercial_project_customers(project_id,customer_id,license_id),
 FOREIGN KEY(customer_id,license_id,device_id) REFERENCES commercial_devices(customer_id,license_id,device_id)
);
CREATE TRIGGER commercial_project_slot_guard BEFORE INSERT ON commercial_project_slots
WHEN NOT EXISTS (
 SELECT 1 FROM commercial_project_customers m JOIN commercial_projects p ON p.project_id=m.project_id
 JOIN commercial_customers c ON c.customer_id=m.customer_id
 JOIN commercial_licenses l ON l.customer_id=m.customer_id AND l.license_id=m.license_id
 JOIN commercial_devices d ON d.customer_id=l.customer_id AND d.license_id=l.license_id AND d.device_id=NEW.device_id
 WHERE m.project_id=NEW.project_id AND m.customer_id=NEW.customer_id AND m.license_id=NEW.license_id
 AND p.status='active' AND c.status='active' AND l.status='active' AND d.revoked_at IS NULL AND l.expires_at>unixepoch()
 AND (SELECT count(*) FROM commercial_project_slots s WHERE s.project_id=m.project_id AND s.customer_id=m.customer_id AND s.license_id=m.license_id)<l.account_limit
)
BEGIN SELECT RAISE(ABORT,'slot allocation denied'); END;
CREATE TRIGGER commercial_project_slot_no_update BEFORE UPDATE ON commercial_project_slots
BEGIN SELECT RAISE(ABORT,'immutable slot'); END;
CREATE VIEW commercial_project_customer_summary AS
SELECT m.project_id,m.customer_id,m.license_id,c.label,l.account_limit,l.feature_mask,l.revision,l.expires_at,
 CASE WHEN p.status<>'active' OR c.status<>'active' OR l.status<>'active' THEN 'inactive'
 WHEN l.expires_at<=unixepoch() THEN 'expired' ELSE 'active' END AS license_state,
 (SELECT count(*) FROM commercial_project_slots s WHERE s.project_id=m.project_id AND s.customer_id=m.customer_id AND s.license_id=m.license_id) AS used_slots
FROM commercial_project_customers m JOIN commercial_projects p ON p.project_id=m.project_id
JOIN commercial_customers c ON c.customer_id=m.customer_id
JOIN commercial_licenses l ON l.customer_id=m.customer_id AND l.license_id=m.license_id;
CREATE VIEW commercial_project_authorized_slots AS
SELECT s.project_id,s.customer_id,s.license_id,s.device_id,s.slot_id,q.feature_mask,q.revision,q.expires_at
FROM commercial_project_slots s JOIN commercial_project_customer_summary q USING(project_id,customer_id,license_id)
JOIN commercial_devices d ON d.customer_id=s.customer_id AND d.license_id=s.license_id AND d.device_id=s.device_id
WHERE q.license_state='active' AND q.used_slots<=q.account_limit AND d.revoked_at IS NULL;
