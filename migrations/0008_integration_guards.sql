-- Additive defense in depth. Existing workspace data remains unchanged.
CREATE TRIGGER deployment_single_insert BEFORE INSERT ON deployment
WHEN EXISTS(SELECT 1 FROM deployment WHERE id<>NEW.id)
BEGIN SELECT RAISE(ABORT,'deployment_isolation'); END;
CREATE TRIGGER deployment_identity_immutable BEFORE UPDATE OF id ON deployment
WHEN NEW.id<>OLD.id
BEGIN SELECT RAISE(ABORT,'deployment_isolation'); END;
CREATE TRIGGER job_deployment_guard BEFORE INSERT ON jobs
WHEN NEW.state IN ('queued','leased','retry_wait','sending') AND NOT (
 (SELECT count(*) FROM deployment)=1 AND EXISTS(SELECT 1 FROM deployment WHERE paused=0 AND mode='personal')
)
BEGIN SELECT RAISE(ABORT,'deployment_inactive'); END;
CREATE TRIGGER schedule_deployment_guard BEFORE INSERT ON schedules
WHEN NEW.state='active' AND NOT (
 (SELECT count(*) FROM deployment)=1 AND EXISTS(SELECT 1 FROM deployment WHERE paused=0 AND mode='personal')
)
BEGIN SELECT RAISE(ABORT,'deployment_inactive'); END;
CREATE TRIGGER schedule_resume_guard BEFORE UPDATE OF state ON schedules
WHEN NEW.state='active' AND OLD.state<>'active' AND NOT (
 (SELECT count(*) FROM deployment)=1 AND EXISTS(SELECT 1 FROM deployment WHERE paused=0 AND mode='personal')
)
BEGIN SELECT RAISE(ABORT,'deployment_inactive'); END;
CREATE TRIGGER schedule_target_guard BEFORE INSERT ON schedule_targets
WHEN NOT EXISTS(SELECT 1 FROM accounts a JOIN groups g ON g.account_id=a.id WHERE a.id=NEW.account_id AND g.id=NEW.group_id AND a.status='mock' AND a.revoked_at IS NULL AND g.enabled=1 AND g.permission='allowed' AND g.removed_at IS NULL)
BEGIN SELECT RAISE(ABORT,'target_not_authorized'); END;
CREATE TRIGGER group_disable_inflight AFTER UPDATE ON groups
WHEN OLD.enabled=1 AND (NEW.enabled=0 OR NEW.permission<>'allowed' OR NEW.removed_at IS NOT NULL)
BEGIN UPDATE jobs SET state='uncertain',safe_error='TARGET_DISABLED_IN_FLIGHT',updated_at=CAST(strftime('%s','now') AS INTEGER) WHERE group_id=NEW.id AND state='sending'; END;
