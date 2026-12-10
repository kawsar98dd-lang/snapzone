-- New commercial database only; apply after 0001.
-- Global monotonic revision, independent from entitlement revision.
CREATE TABLE commercial_lease_issuances (
    revision INTEGER PRIMARY KEY AUTOINCREMENT CHECK(revision BETWEEN 1 AND 9007199254740991),
    customer_id TEXT NOT NULL,
    license_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    nonce TEXT NOT NULL CHECK(length(nonce)=43 AND nonce NOT GLOB '*[^A-Za-z0-9_-]*'),
    fingerprint TEXT NOT NULL CHECK(length(fingerprint)=64 AND fingerprint NOT GLOB '*[^0-9a-f]*'),
    account_limit INTEGER NOT NULL CHECK(account_limit IN (5,10,15,20,30)),
    feature_mask INTEGER NOT NULL CHECK(feature_mask BETWEEN 0 AND 31),
    entitlement_revision INTEGER NOT NULL CHECK(entitlement_revision>=1),
    issued_at INTEGER NOT NULL CHECK(issued_at>0),
    expires_at INTEGER NOT NULL CHECK(expires_at>issued_at AND expires_at-issued_at<=86400),
    UNIQUE(customer_id,license_id,device_id,nonce),
    FOREIGN KEY(customer_id,license_id,device_id) REFERENCES commercial_devices(customer_id,license_id,device_id)
);
-- Defense in depth: no issuance on inactive, expired or mismatched entitlement.
CREATE TRIGGER commercial_lease_eligible BEFORE INSERT ON commercial_lease_issuances
WHEN NOT EXISTS (
    SELECT 1 FROM commercial_devices d
    JOIN commercial_licenses l ON l.customer_id=d.customer_id AND l.license_id=d.license_id
    JOIN commercial_customers c ON c.customer_id=d.customer_id
    WHERE d.customer_id=NEW.customer_id AND d.license_id=NEW.license_id AND d.device_id=NEW.device_id
      AND d.key_fingerprint=NEW.fingerprint AND d.revoked_at IS NULL
      AND c.status='active' AND l.status='active'
      AND l.expires_at>=NEW.expires_at AND l.revision=NEW.entitlement_revision
      AND l.account_limit=NEW.account_limit AND l.feature_mask=NEW.feature_mask
)
BEGIN SELECT RAISE(ABORT,'ineligible lease'); END;
CREATE TRIGGER commercial_lease_no_update BEFORE UPDATE ON commercial_lease_issuances
BEGIN SELECT RAISE(ABORT,'immutable lease receipt'); END;
CREATE TRIGGER commercial_lease_no_delete BEFORE DELETE ON commercial_lease_issuances
BEGIN SELECT RAISE(ABORT,'immutable lease receipt'); END;
