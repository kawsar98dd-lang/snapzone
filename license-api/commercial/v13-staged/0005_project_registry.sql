-- STAGED ONLY: apply after reviewed 0001-0004 on the commercial database.
-- No changes to existing tables, v1 endpoints, signing keys or activation grants.
CREATE TABLE commercial_projects (
  project_id TEXT PRIMARY KEY NOT NULL CHECK(length(project_id) BETWEEN 1 AND 64 AND project_id NOT GLOB '*[^a-z0-9_-]*'),
  label TEXT NOT NULL CHECK(length(label) BETWEEN 1 AND 120),
  status TEXT NOT NULL CHECK(status IN ('active','disabled'))
);
CREATE TABLE commercial_project_assignments (
  customer_id TEXT NOT NULL,
  license_id TEXT NOT NULL,
  project_id TEXT NOT NULL,
  status TEXT NOT NULL CHECK(status IN ('active','disabled')),
  PRIMARY KEY(customer_id,license_id,project_id),
  FOREIGN KEY(customer_id,license_id) REFERENCES commercial_licenses(customer_id,license_id),
  FOREIGN KEY(project_id) REFERENCES commercial_projects(project_id)
);
CREATE TABLE commercial_global_slots (
  customer_id TEXT NOT NULL,
  license_id TEXT NOT NULL,
  project_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  slot_id TEXT NOT NULL CHECK(length(slot_id)=36),
  PRIMARY KEY(customer_id,license_id,slot_id),
  FOREIGN KEY(customer_id,license_id,project_id) REFERENCES commercial_project_assignments(customer_id,license_id,project_id),
  FOREIGN KEY(customer_id,license_id,device_id) REFERENCES commercial_devices(customer_id,license_id,device_id)
);
CREATE INDEX commercial_global_slots_project ON commercial_global_slots(customer_id,license_id,project_id,device_id);
-- A single atomic INSERT is the allocation boundary. Count all reservations,
-- including disabled projects/revoked devices, until a trusted release confirms cleanup.
CREATE TRIGGER commercial_global_slot_guard BEFORE INSERT ON commercial_global_slots
WHEN NOT EXISTS (
  SELECT 1 FROM commercial_project_assignments a
  JOIN commercial_projects p ON p.project_id=a.project_id
  JOIN commercial_licenses l ON l.customer_id=a.customer_id AND l.license_id=a.license_id
  JOIN commercial_customers c ON c.customer_id=l.customer_id
  JOIN commercial_devices d ON d.customer_id=l.customer_id AND d.license_id=l.license_id AND d.device_id=NEW.device_id
  WHERE a.customer_id=NEW.customer_id AND a.license_id=NEW.license_id AND a.project_id=NEW.project_id
    AND a.status='active' AND p.status='active' AND l.status='active' AND c.status='active'
    AND d.revoked_at IS NULL AND l.expires_at>unixepoch()
    AND (SELECT count(*) FROM commercial_global_slots s WHERE s.customer_id=l.customer_id AND s.license_id=l.license_id)<l.account_limit
)
BEGIN SELECT RAISE(ABORT,'slot allocation denied'); END;
CREATE TRIGGER commercial_global_slot_immutable BEFORE UPDATE ON commercial_global_slots
BEGIN SELECT RAISE(ABORT,'slot must be released and allocated'); END;
-- Live authorization, never a cached permission. A downgrade below usage fails
-- closed for all slots until the owner releases enough reservations.
CREATE VIEW commercial_project_entitlements AS
SELECT a.customer_id,a.license_id,a.project_id,d.device_id,l.account_limit,l.feature_mask,l.revision,l.expires_at,
  (SELECT count(*) FROM commercial_global_slots s WHERE s.customer_id=l.customer_id AND s.license_id=l.license_id) AS allocated
FROM commercial_project_assignments a
JOIN commercial_projects p ON p.project_id=a.project_id
JOIN commercial_licenses l ON l.customer_id=a.customer_id AND l.license_id=a.license_id
JOIN commercial_customers c ON c.customer_id=l.customer_id
JOIN commercial_devices d ON d.customer_id=l.customer_id AND d.license_id=l.license_id
WHERE a.status='active' AND p.status='active' AND l.status='active' AND c.status='active'
  AND d.revoked_at IS NULL AND l.expires_at>unixepoch();
CREATE VIEW commercial_authorized_slots AS
SELECT s.customer_id,s.license_id,s.project_id,s.device_id,s.slot_id,e.feature_mask,e.revision,e.expires_at
FROM commercial_global_slots s JOIN commercial_project_entitlements e
ON e.customer_id=s.customer_id AND e.license_id=s.license_id AND e.project_id=s.project_id AND e.device_id=s.device_id
WHERE e.allocated<=e.account_limit;
