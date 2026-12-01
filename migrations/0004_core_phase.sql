-- Additive core phase. No real Telegram identifiers or sessions are created by demo endpoints.
ALTER TABLE accounts ADD COLUMN display_name TEXT;
ALTER TABLE groups ADD COLUMN removed_at INTEGER;
CREATE INDEX groups_account_title ON groups(account_id,title,id);
CREATE INDEX jobs_schedule_state ON jobs(schedule_id,state);
CREATE TRIGGER post_media_ready BEFORE INSERT ON post_media
WHEN NOT EXISTS (SELECT 1 FROM media WHERE id=NEW.media_id AND state='ready')
BEGIN SELECT RAISE(ABORT,'media_not_ready'); END;
CREATE TRIGGER post_media_immutable_insert BEFORE INSERT ON post_media
WHEN EXISTS (SELECT 1 FROM jobs WHERE post_id=NEW.post_id) OR EXISTS (SELECT 1 FROM schedules WHERE post_id=NEW.post_id)
BEGIN SELECT RAISE(ABORT,'post_in_use'); END;
CREATE TRIGGER post_media_immutable_delete BEFORE DELETE ON post_media
WHEN EXISTS (SELECT 1 FROM jobs WHERE post_id=OLD.post_id) OR EXISTS (SELECT 1 FROM schedules WHERE post_id=OLD.post_id)
BEGIN SELECT RAISE(ABORT,'post_in_use'); END;
CREATE TRIGGER job_attempt_start AFTER UPDATE OF state ON jobs
WHEN NEW.state='sending' AND OLD.state='leased'
BEGIN INSERT INTO job_attempts(id,job_id,started_at) VALUES(NEW.attempt_id,NEW.id,NEW.updated_at); END;
CREATE TRIGGER job_attempt_finish AFTER UPDATE OF state ON jobs
WHEN OLD.state='sending' AND NEW.state<>'sending'
BEGIN UPDATE job_attempts SET finished_at=NEW.updated_at,outcome=NEW.state,error_code=NEW.safe_error WHERE id=OLD.attempt_id; END;
-- A version change invalidates pending jobs atomically, including a concurrent claim.
CREATE TRIGGER schedule_version_cancel AFTER UPDATE OF version ON schedules
WHEN NEW.version<>OLD.version
BEGIN UPDATE jobs SET state='cancelled',updated_at=CAST(strftime('%s','now') AS INTEGER) WHERE schedule_id=NEW.id AND schedule_version<>NEW.version AND state IN ('queued','leased','retry_wait'); END;
