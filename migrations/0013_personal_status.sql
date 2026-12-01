-- Read-only owner session health. No identity, session, phone, chat or credential data.
CREATE TABLE owner_personal_status (
 deployment_id TEXT PRIMARY KEY REFERENCES deployment(id),
 generation INTEGER NOT NULL,
 checked_at INTEGER NOT NULL,
 state TEXT NOT NULL CHECK(state IN ('missing','verified','unauthorized','identity_mismatch','unavailable','quarantined')),
 target_state TEXT NOT NULL CHECK(target_state IN ('not_checked','owned','not_confirmed')),
 CHECK(state='verified' OR target_state='not_checked')
);
