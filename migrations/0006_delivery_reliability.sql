-- Additive diagnostics; no live delivery enabled.
CREATE INDEX jobs_lease_recovery ON jobs(state,lease_until,fence);
CREATE INDEX jobs_attempt_lookup ON jobs(attempt_id);
CREATE TABLE schedule_runs (
 schedule_id TEXT NOT NULL REFERENCES schedules(id),
 schedule_version INTEGER NOT NULL,
 occurrence_at INTEGER NOT NULL,
 recorded_at INTEGER NOT NULL,
 outcome TEXT NOT NULL CHECK(outcome IN ('queued','no_targets','missed','invalid_rule')),
 job_count INTEGER NOT NULL CHECK(job_count>=0),
 PRIMARY KEY(schedule_id,schedule_version,occurrence_at)
);
CREATE INDEX schedule_runs_recent ON schedule_runs(recorded_at DESC,schedule_id);
