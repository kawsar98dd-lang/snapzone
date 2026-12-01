# Major Phase 01 — Workspace and Core Engine Foundation (1.1.0-dev)

This consolidated update is based on 1.0.1-dev. All earlier migrations are preserved. This is a **development simulation milestone, not a live Telegram release**.

## Implemented
- Demo-only accounts: create, list, disconnect, explicit demo sync scenarios initial/renamed/removed. Numeric peer identity remains stable after a simulated rename; a removed target is disabled and queued work is blocked; reappearance requires opt-in again. Demo IDs are hardcoded fictional fixtures, not discovered Telegram accounts. Groups API supports cursor pagination and account filtering. The Android screen currently consumes the first page only.
- Media-ready attachment manifests: 1–10 distinct ready image/video media records, bounded captions, media-only drafts, atomic insert, immutable attachments after scheduling and referenced media deletion protection. Worker start returns an ordered metadata manifest, not media bytes. Attachment editing requires a new draft. No actual Telegram upload or delivery.
- Once/daily/weekly/interval scheduling, missed occurrence skip, versioned edit and cancellation; DB trigger cancels pending jobs of older versions atomically. One-shot schedules retain active state with NULL next_due until explicitly cancelled (jobs remain eligible); UI shows raw state/epoch. Daily/weekly are fixed elapsed intervals in Asia/Dhaka, not generalized DST-aware rules. No catch-up burst.
- Pending job cancellation and job attempt history; expired sending jobs carry JOB_UNCERTAIN. Mock completion still recorded failed/MOCK_ONLY, not sent. No automatic retry of uncertain sends.
- Native Compose source for demo account creation, opt-in, group identity, Android document picker, bounded checksum upload, media selection, target selection, confirmation, job creation, schedule time/rule editing and pause/cancel, pending job cancellation. Serialized API refresh calls. Android state mutation aliases POST /v1/groups/{id} and POST /v1/schedules/{id} avoid uncertain PATCH support on older HTTP stacks. No live auth screen, no APK build verified. UI pagination, complete localization/accessibility, visual QA and persistent upload recovery remain unfinished.
- Additive migration 0004 preserves baseline records and adds indexes and DB triggers for attachment/attempt/schedule invariants. Test upgrade from populated 1.0.1 SQLite schema.

## Validation actual
`edge-test-v110.txt`: TypeScript compilation and 14 Node/SQLite tests pass. `worker-test-v110.txt`: 8 Python tests pass, including additive upgrade. Fake R2 bucket only. No Android Gradle/SDK, real D1/R2, live Telegram, Docker build, GitHub Actions, load test or production deployment executed. No external account or credentials were created. Android source changes are uncompiled; do not treat them as working APK. Existing baseline reports are historical.

## Remaining major phases / release blockers
1. Authorized live account connection and session lifecycle: design and validate the protected first-party authorization channel, official Telegram authorization/2FA, session vault integration, revocation and live group sync. Do not collect customer authentication secrets or bypass Telegram restrictions. Keep live gate closed until independent acceptance. No real posts can be sent by this version.
2. Live delivery and operational reliability: permitted private test targets, media retrieval/upload, rate limits, flood wait, safe reconciliation, real D1/R2 concurrency, load/RAM tests, Android build and device test. Worker remains mock-only.
3. Commercial and operations: signed entitlements, manual payment approval, encrypted backup/restore and revocation-safe recovery, proper provisioning, protected release signing and final QA. Commercial delivery is still gated. No guaranteed uptime or cost.

No production release or claim of completeness. Do not deploy for commercial use. Run CI and live acceptance only in separately authorized test environment.
