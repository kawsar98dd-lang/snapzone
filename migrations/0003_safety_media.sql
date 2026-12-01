-- Additive, preserves existing deployment data.
ALTER TABLE templates ADD COLUMN version INTEGER NOT NULL DEFAULT 1;
CREATE TABLE used_refresh_tokens (token_hash TEXT PRIMARY KEY, device_id TEXT NOT NULL REFERENCES devices(id), used_at INTEGER NOT NULL);
CREATE INDEX used_refresh_device ON used_refresh_tokens(device_id);
CREATE INDEX post_media_media ON post_media(media_id);
ALTER TABLE media ADD COLUMN reservation_key TEXT;
CREATE UNIQUE INDEX media_reservation_key ON media(reservation_key);
