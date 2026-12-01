-- Additive payment review and entitlement version high-water mark.
ALTER TABLE payment_requests ADD COLUMN status TEXT NOT NULL DEFAULT 'pending' CHECK(status IN ('pending','approved','rejected'));
ALTER TABLE payment_requests ADD COLUMN reviewed_at INTEGER;
ALTER TABLE payment_requests ADD COLUMN review_reason TEXT;
CREATE INDEX payment_status_recent ON payment_requests(status,created_at);
CREATE TRIGGER payment_review_audit AFTER UPDATE OF status ON payment_requests
WHEN OLD.status='pending' AND NEW.status IN ('approved','rejected')
BEGIN INSERT INTO audit_logs VALUES(lower(hex(randomblob(16))),'owner','payment_'||NEW.status,NEW.id,NEW.reviewed_at); END;
CREATE TRIGGER payment_review_immutable BEFORE UPDATE ON payment_requests
WHEN OLD.status<>'pending' OR NEW.status='pending' OR NEW.reviewed_at IS NULL OR NEW.review_reason IS NULL OR NEW.channel<>OLD.channel OR NEW.reference<>OLD.reference OR NEW.amount_minor<>OLD.amount_minor OR NEW.id<>OLD.id OR NEW.created_at<>OLD.created_at
BEGIN SELECT RAISE(ABORT,'invalid_payment_review'); END;
CREATE TABLE entitlement_versions(deployment_id TEXT PRIMARY KEY REFERENCES deployment(id),version INTEGER NOT NULL CHECK(version>=1));
