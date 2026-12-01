# V2.2.0 — Channel Media Integration RC

Scope decision: original personal-account architecture is still incomplete. This revision expands only the existing owner-controlled, single-channel Bot API pilot. It is not a substitute for OTP/2FA personal accounts. No accounts or secrets were collected; no production deployment occurred.

## Implementation
- Edge and worker require explicit LIVE_BOT_MEDIA=true; edge additionally requires private R2 MEDIA binding and pinned bot/channel configuration. Default false. Existing text-only pilot remains unchanged when disabled.
- Immediate and scheduled posts support JPEG/PNG/MP4, 1–4 attachments, 8 MiB per file, 16 MiB per post, captions up to 1024 UTF-16 units. These are conservative application limits, not provider limits. WebP remains draft-only for this pilot. Actual provider image/video decoding and timeouts remain unverified.
- Only worker scoped secret, current deployment fence, current sending attempt and authorized target can read attachments belonging to that job, before one-time send authorization. No public R2 URL. Worker verifies exact size, MIME and SHA-256. No automatic retries of delivery; malformed or partial receipt is uncertain and disables target. Existing per-channel pacing/cooldown and consent still apply.
- Multipart requests to official Bot API sendPhoto/sendVideo/sendMediaGroup. Album caption only on first item; complete unique message IDs required. Existing first ID remains compatible. Migration 0012 adds delivery_message_ids JSON to jobs. Offline backup schema 7–11 upgrades to 12 in paused staging; schema 12 receipts preserved.
- Android readiness and send-confirmation wording updated; APK not built. Offline generator --pilot-media flag requires bucket and pinned IDs. Android direct auth, personal multi-account sync, commercial entitlement enforcement and automatic cloud backup remain absent.

## Staging checklist (not production approval)
1. Use a disposable, owner-controlled test channel and dedicated bot. Read LIVE_PILOT_RC_BN.md and STAGING_VERIFICATION_BN.md for the prior baseline; keep deployment paused. Use the same isolated deployment, apply 0012 after 0011 on a staging copy, preserve backups. Never share tokens in Git or logs.
2. Generate offline configuration with scripts/generate_deployment.py using --slug, --database-id, --bucket, --pilot-bot-id, --pilot-chat-id and --pilot-media. Both worker and edge need LIVE_BOT_MEDIA=true. All other owner/worker secret and pinned-ID requirements remain. Existing owner resume and target opt-in are required. Do not migrate demo targets into live targets.
3. Build APK and verify private R2 upload. Confirm text first, then a small JPEG, then short MP4, then two-item album; observe existing cooldown (at least 15 minutes between attempts). Verify the actual message(s) in the test channel against Activity API. Album IDs are returned as JSON text in delivery_message_ids; first remains in delivery_message_id. Never manually resend an uncertain result without inspecting the channel.
4. Test loss of permission, corrupt/missing object, cooldown, worker restart and emergency stop; verify no duplicate sends. Re-run staging checker for the first ID and manually inspect every album ID. Keep deployment paused after testing. Production gate remains blocked.

## Actual local validation
- npm ci + npm test: 46 passed, 0 failed, SQLite adapter and mocked R2 only.
- Python unittest: 43 passed, 0 failed, mocked Telegram responses and local SQLite/backup. Existing tests may emit SQLite ResourceWarning; no assertion failed.
- Release gate exit 1 expected; all 12 production acceptance categories blocked. No SDK/Gradle/Docker available; no Android build, real Telegram requests, Cloudflare D1/R2, CI, memory/throughput test or provider deployment. No claim of error-free source.
- Official API reference: https://core.telegram.org/bots/api (sendPhoto, sendVideo, sendMediaGroup).
