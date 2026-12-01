-- Separate control plane; not connected to the development edge API.
CREATE TABLE deployments(id TEXT PRIMARY KEY, created_at INTEGER NOT NULL, revoked_at INTEGER);
CREATE TABLE payments(id TEXT PRIMARY KEY, deployment_id TEXT NOT NULL REFERENCES deployments(id), channel TEXT NOT NULL, reference TEXT NOT NULL, amount_minor INTEGER NOT NULL CHECK(amount_minor>0), status TEXT NOT NULL CHECK(status IN ('pending','approved','rejected')), created_at INTEGER NOT NULL, UNIQUE(channel,reference));
CREATE TABLE entitlements(deployment_id TEXT NOT NULL REFERENCES deployments(id), version INTEGER NOT NULL, expires_at INTEGER NOT NULL, revoked_at INTEGER, PRIMARY KEY(deployment_id,version));
CREATE TABLE audit(id TEXT PRIMARY KEY, actor TEXT NOT NULL, action TEXT NOT NULL, created_at INTEGER NOT NULL);
