# TGPostOne V14.5 — offline development checkpoint (partial, not production ready)

Permanent objective: One Master Admin, One Central License Server, One Permanent License Database, One Reusable Source Code, Multiple Independent Projects.

Base: user-provided TGPostOne-V14.4-Offline-Full-Source.zip. Its source checkpoint is c1efc54598225290bf6caa5c5c785e42d6db6111 plus V14.4 offline changes. No external GitHub write, Actions, APK build, Cloudflare deployment, project registration, or live Telegram action in V14.5. No signing key, application ID, versionCode, migrations, secrets, or production customer data changed.

## New source
- `ProjectPostLedger.kt` / `ProjectPostStore.kt`: bounded atomic metadata, isolated under existing project/customer/license/slot vault, no message body. Commit pending before dispatch. Uncertain dispatch never retries automatically or expires. Explicit owner review is not delivery evidence. Terminal history prunes after seven days from the latest relevant time; scheduled entries keep through seven days after planned send; unresolved entries remain. Limit 50; capacity blocks rather than evicts. Pruning runs on access, not continuously while app is closed.
- `ProjectNativeLoginPanel.kt`: bounded local-chat search, group preview only, explicit single text post to owned channel only. Fresh membership/ownership, project identity and feature authorization. One-time Telegram schedule (5 min–7 days), no collision if provider snapshot incomplete, explicit edit/cancel of app-confirmed text schedules with matching provider snapshot and permission check, result from exact readback. No automated group sends, no automatic retry or recurring sends. Native result timeout remains uncertain. Server-accepted schedules may survive license revocation.
- Separate `tgpOwnedTextAcceptance` Gradle property defaults off and requires the existing approved V2 native acceptance configuration. Does not enable old V1 send path. Native compilation is NOT verified; do not use flag in production until private compile, lint, physical and live acceptance pass.
- V2 media picker with foreground/session lifecycle, photo/video, group permission-based single post, daily/weekly review reminders, final polished UI and Android optimization remain pending. Existing V1 modules retained and not silently enabled for V2. No promise of free unattended repeat scheduling.

## Actual tests run this turn
- 137/137 Node commercial/central license tests; 48/48 SQLite tests in existing consolidated runner. Log `license-regression.txt`.
- 23/23 pure Kotlin JVM ledger, retention, duplicate prevention and schedule receipt rules. Log `ledger-test.txt`. Does not exercise Android AtomicFile, Compose, TDLib JNI or real Telegram/Cloudflare. Existing Kotlin slot/security tests from V14.4 are historical, not counted here.
- Reproduce focused tests from repo root with `bash scripts/test-v145-offline-ledger.sh` (Kotlin/JDK installed).

## Remaining release gates
1. Complete V2 media and permitted operation integration, project-scoped media cleanup, review-only daily/weekly workflow, UI and performance, integration and lifecycle tests. Reconcile picker foreground fence; never leak URI, session, or OTP. Keep existing package/key/DB. Resolve any compile errors using the exact approved TDLib revision; no release-ready claim until verification.
2. Only once all source modules ready and offline tests pass, upload one reviewed consolidated batch and run focused GitHub CI/private native build. No public signing secrets. Verify actual registered project metadata, central signed V2 trust/activation, packages, slot isolation and OTP/2FA, then physical own-channel post/media/schedule/control acceptance. Provider permission required. No production deployment now.
3. V15.0 signed final release only after live and physical acceptance.
