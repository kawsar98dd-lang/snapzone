# TGPostOne — V11 commercial development

**Current status:** formerly Native AutoPoster PRO. Permanent D1 migration and disabled Worker bootstrap passed in owner-approved GitHub runs 48746532018 and 48752116203. The TGPostOne display-brand update is source-only until the next verified APK and Worker release. Existing package IDs, signing, license protocol, Worker names, database and URLs are unchanged. See [brand and live-domain checklist](docs/V11_TGPOSTONE_BRAND_AND_DOMAINS_BN.md). Live activation, native account acceptance and production release remain blocked.

**Latest status (V10.2):** debug-only screenshot review for safe screens, improved Compose layout, explicit theme selector and pre-enrollment public API diagnostics. All production gates remain blocked. See [V10.2 review and Android-only next steps](docs/ANDROID_UI_REVIEW_V10.2_BN.md).

**Previous status (V10.1):** Android SDK setup and preflight in all three APK workflows; fixes missing sdkmanager configuration. Actual Android build still requires GitHub CI. See [CI fix instructions](docs/ANDROID_CI_FIX_V10.1_BN.md).

**Previous status (V10.0):** Android review source with isolated `.dev` APK ID, dashboard auto-load, draft/template editing, paged account/group lists, stricter validation, and GitHub build artifact verification. See [Android review instructions](docs/ANDROID_REVIEW_V10_BN.md). Not a production release.

**Previous status (V9.0):** Separate non-debuggable staging variant and gated signing workflow with package/certificate verification. No APK built or signed locally. Read [APK preparation and remaining gates](docs/APK_PREPARATION_V9_BN.md).

**Previous status (V8.0):** Revoked account history with job-state summaries, token-hash cleanup on device revocation, and a maintenance-only encrypted backup cycle with independently audited replica on a separate mounted filesystem. See [V8.0 integration and limitations](docs/RECOVERY_ACCOUNT_AUDIT_V8_BN.md). No change to live scope.

**Previous status (V7.0):** Fenced channel synchronization, stale permission blocking, safe bot resume, exact job receipts, Android readiness and activity source, and deadline-aware worker polling. See [V7.0 operations guide and blockers](docs/OPERATIONS_V7_BN.md). Not production-ready; live scope unchanged.

**Previous status (V5.0):** licensed customer workspace editing checks current signed entitlement, and an offline encrypted backup runner publishes only after staging restore verification. Customer delivery, multi-account and full group sync remain absent. No live testing. See [V5.0 changes and blockers](docs/WORKSPACE_BACKUP_V5_BN.md).

**Previous status (V4.1):** experimental personal text/photo/video/album integration in a single owned channel, optional and default disabled. Scoped R2 attachments, media receipts, owner-mode staging checks and personal container build source included. Multi-account, general group sync, production APK, commercial enforcement and cloud backup remain incomplete or unverified. See [V4.1 setup and evidence](docs/PERSONAL_MEDIA_V4.1_BN.md).

**Previous status (3.0.0 owner authorization development):** isolated owner-only MTProto phone/code/2FA source with encrypted local vault, debug Android form and mocked local TLS tests. Real Telethon/Android authorization and personal posting remain unverified or unimplemented. V2.2 channel pilot preserved. Read [current scope and blockers](docs/PERSONAL_AUTH_V3_BN.md).

**Development baseline, not production-ready or a complete V1.0.** This is a clean-slate source tree based on the supplied engineering ZIP. The original specification is preserved under `docs/specification/`. No old project code, database or sessions were used. No accounts, credentials, Telegram traffic, deployment, or GitHub Actions execution occurred.

## Included
- Native Kotlin/Compose development client, HTTPS pairing, Keystore-backed token storage, Bengali/English labels, demo workspace actions, media upload source and draft/job/schedule controls.
- TypeScript Cloudflare-compatible Fetch/D1 API core, SQLite migrations, enrollment, rotating token, mock-only queue/recurrence, permission checks and worker fencing.
- Python mock worker and AES-GCM encryption tests. Mock mode never sends a Telegram message; simulated deliveries are marked failed/MOCK_ONLY, never sent. Explicit experimental Bot API and personal text modes have separate connectors.
- Separate commercial schema (not connected), offline configuration generator, development CI, Docker template.

## Actual validation
Read `docs/VALIDATION.md` and the test output logs. Local tests use Node's SQLite adapter, not Cloudflare D1. The Android SDK, Gradle and Docker are absent; Android builds and containers have not been verified. All production functions remain gated. **Do not deploy or sell this version.**

## Local checks
```
cd edge-api
npm ci
# TypeScript 5.8.3 must be available on PATH.
npm test
cd ..
python -m unittest discover -s tests -v
```
Python vault tests require `cryptography==46.0.4` (available in validation environment). `python -m worker_engine` from `worker-engine/` exits safely unless explicit mock mode and HTTPS scoped configuration are supplied. The existing Bot API pilot and isolated owner authorization source are described in the latest notes; V4.0 integrates the saved owner session with a separate experimental owned-channel text worker mode.

## V1.0.1 development update
See [update, API decisions and blockers](docs/UPDATE_V1.0.1.md). Apply additive migration 0003 to a test database. This is not a production release; do not enable live or commercial delivery.

## Major Phase 01 (1.1.0-dev)
See [core phase changes and current validation](docs/PHASE_01_CORE_V1.1.md). Apply additive migration 0004 after 0001–0003 on a test database. 14 edge + 8 Python tests passed locally. Live and commercial delivery remain disabled. Android changes have not been compiled.

## Major Phase 02 (1.2.0-dev)
See [account lifecycle, security changes and remaining blockers](docs/PHASE_02_ACCOUNT_SECURITY_V1.2.md). Apply migration 0005 after 0001–0004 on a test copy. Live authorization remains blocked; this is not a live connection release. See actual test logs for counts.

## Major Phase 03 (1.3.0-dev)
See [delivery reliability and scheduler observability](docs/PHASE_03_DELIVERY_RELIABILITY_V1.3.md). Apply additive migration 0006 after 0001–0005 on a test copy. 24 edge + 15 Python tests passed locally. Live authorization/posting, Android build, commercial operation and production acceptance remain blocked.

## Major Phase 04 (1.4.0-dev)
See [commercial and infrastructure development](docs/PHASE_04_COMMERCIAL_INFRA_V1.4.md). Adds migration 0007, owner payment review, signed entitlement metadata, offline license ledger and encrypted staging backup/restore. These do not activate commercial or Telegram delivery. The original architecture and all prior safety gates remain. See latest test logs. Do not deploy or sell.

## Major Phase 05 (1.5.0-dev) — integration and release gate
See [release acceptance and actual evidence](docs/PHASE_05_INTEGRATION_ACCEPTANCE_V1.5.md). Apply additive migration 0008 on a test copy after 0001–0007. Single-deployment binding is enforced before authenticated routes or cron delivery. Owner/worker credentials must be distinct; owner can list/revoke device sessions and explicitly resume personal mock mode without reactivating old schedules. Emergency stop pauses schedules; group permission loss during an attempt quarantines it. The standalone Python worker was exercised against the local TypeScript API over HTTPS with an ephemeral test certificate; only mock outcomes are possible. Offline bootstrap starts paused; schema-7 backups can be restored into schema-8 paused staging. **Not a production release. No live Telegram connector or verified APK.**

## V2.0.0-dev — production acceptance and hardening
Apply additive migration 0009 on a test copy after 0001–0008. See [actual changes and validation](docs/PHASE_06_PRODUCTION_ACCEPTANCE_V2.0.md). 62 local tests passed; production acceptance remains blocked. `python scripts/release_gate.py` intentionally returns 1. The manual Release acceptance workflow is unexecuted and contains no deploy or release publishing step. Do not deploy or sell as a production Auto Poster; live account connection and delivery are absent.

## Latest staging verification revision
Use `docs/STAGING_VERIFICATION_BN.md` for migration 0011 and actual local test evidence. The full source remains a single-channel Bot API staging pilot, not a personal account production release. Do not ignore the release gate.
