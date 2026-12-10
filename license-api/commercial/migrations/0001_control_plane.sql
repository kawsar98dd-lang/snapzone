-- V11 commercial control plane ONLY. Apply to a new D1 binding, never legacy D1.
-- D1 enforces foreign keys; local SQLite test explicitly enables them.
CREATE TABLE commercial_customers (
    customer_id TEXT PRIMARY KEY NOT NULL CHECK(length(customer_id)=36),
    label TEXT NOT NULL CHECK(length(label) BETWEEN 1 AND 120),
    status TEXT NOT NULL CHECK(status IN ('active','suspended')),
    created_at INTEGER NOT NULL CHECK(created_at>0)
);
CREATE TABLE commercial_licenses (
    customer_id TEXT NOT NULL,
    license_id TEXT NOT NULL CHECK(length(license_id)=36),
    account_limit INTEGER NOT NULL CHECK(account_limit IN (5,10,15,20,30)),
    feature_mask INTEGER NOT NULL CHECK(feature_mask BETWEEN 0 AND 31),
    status TEXT NOT NULL CHECK(status IN ('active','suspended','revoked')),
    revision INTEGER NOT NULL CHECK(revision>=1),
    created_at INTEGER NOT NULL CHECK(created_at>0),
    expires_at INTEGER NOT NULL CHECK(expires_at>created_at),
    PRIMARY KEY(customer_id,license_id),
    UNIQUE(customer_id),
    FOREIGN KEY(customer_id) REFERENCES commercial_customers(customer_id)
);
CREATE TABLE commercial_devices (
    customer_id TEXT NOT NULL,
    license_id TEXT NOT NULL,
    device_id TEXT NOT NULL CHECK(length(device_id)=36),
    key_fingerprint TEXT NOT NULL CHECK(length(key_fingerprint)=64 AND key_fingerprint NOT GLOB '*[^0-9a-f]*'),
    enrolled_at INTEGER NOT NULL CHECK(enrolled_at>0),
    revoked_at INTEGER CHECK(revoked_at IS NULL OR revoked_at>=enrolled_at),
    PRIMARY KEY(customer_id,license_id,device_id),
    UNIQUE(key_fingerprint),
    FOREIGN KEY(customer_id,license_id) REFERENCES commercial_licenses(customer_id,license_id)
);
-- One active phone per customer license is the proposed initial policy.
CREATE UNIQUE INDEX commercial_one_active_device ON commercial_devices(customer_id,license_id) WHERE revoked_at IS NULL;
CREATE TABLE commercial_activation_codes (
    code_digest TEXT PRIMARY KEY NOT NULL CHECK(length(code_digest)=64 AND code_digest NOT GLOB '*[^0-9a-f]*'),
    customer_id TEXT NOT NULL,
    license_id TEXT NOT NULL,
    created_at INTEGER NOT NULL CHECK(created_at>0),
    expires_at INTEGER NOT NULL CHECK(expires_at>created_at),
    consumed_at INTEGER CHECK(consumed_at IS NULL OR (consumed_at>=created_at AND consumed_at<expires_at)),
    consumed_device_id TEXT,
    CHECK((consumed_at IS NULL AND consumed_device_id IS NULL) OR (consumed_at IS NOT NULL AND consumed_device_id IS NOT NULL)),
    FOREIGN KEY(customer_id,license_id) REFERENCES commercial_licenses(customer_id,license_id),
    FOREIGN KEY(customer_id,license_id,consumed_device_id) REFERENCES commercial_devices(customer_id,license_id,device_id)
);
CREATE INDEX commercial_codes_tenant ON commercial_activation_codes(customer_id,license_id,expires_at);
CREATE TABLE commercial_audit (
    customer_id TEXT NOT NULL,
    event_id TEXT NOT NULL CHECK(length(event_id)=36),
    action TEXT NOT NULL CHECK(action IN ('customer_created','customer_suspended','customer_resumed','license_issued','license_changed','license_revoked','device_enrolled','device_revoked','activation_issued','activation_redeemed')),
    created_at INTEGER NOT NULL CHECK(created_at>0),
    PRIMARY KEY(customer_id,event_id),
    FOREIGN KEY(customer_id) REFERENCES commercial_customers(customer_id)
);
CREATE INDEX commercial_audit_tenant_time ON commercial_audit(customer_id,created_at DESC,event_id);
-- Entitlement mutations must advance revision; revoked licenses cannot be revived.
CREATE TRIGGER commercial_license_revision_guard BEFORE UPDATE ON commercial_licenses
WHEN NEW.customer_id<>OLD.customer_id OR NEW.license_id<>OLD.license_id
 OR NEW.created_at<>OLD.created_at OR NEW.revision<=OLD.revision
 OR (OLD.status='revoked' AND NEW.status<>'revoked')
BEGIN SELECT RAISE(ABORT,'invalid license mutation'); END;
-- Consumed activation codes cannot be reset or rebound.
CREATE TRIGGER commercial_code_replay_guard BEFORE UPDATE ON commercial_activation_codes
WHEN OLD.consumed_at IS NOT NULL OR NEW.code_digest<>OLD.code_digest
 OR NEW.customer_id<>OLD.customer_id OR NEW.license_id<>OLD.license_id
 OR NEW.created_at<>OLD.created_at OR NEW.expires_at<>OLD.expires_at
BEGIN SELECT RAISE(ABORT,'invalid activation mutation'); END;
