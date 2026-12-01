# V1.5.0-dev — integration and release acceptance

Decision: the requested complete production source is **NOT delivered**. This is a consolidated source improvement of V1.4.0, not an implementation of live Telegram login/posting. The original handoff explicitly requires safe gating if authorized integration cannot be validated. No external credentials, production deployment, Telegram calls or external account setup occurred. No architecture substitutions were made in this phase. No live, commercial or signed release flags are activated.

## Code changes
- Migration 0008 adds a single-deployment insert/identity guard; authorization-sensitive job and schedule insert/resume guards; target guard on schedule target insertion; in-flight group permission loss transitions to uncertain. Existing rows are not deleted. A database already containing multiple deployment rows is not repaired automatically; API rejects it and requires owner review.
- Every non-public-health route checks the single DB deployment against `DEPLOYMENT_ID`; cron/queue checks also enforce this. This costs additional D1 queries and actual D1 latency/cost is unmeasured. Scope credentials separately, reject identical owner/worker secrets, require the 64 lowercase hexadecimal format. This is not MFA or a substitute for per-deployment binding configuration.
- Owner endpoints `GET /v1/owner/devices`, `POST /v1/owner/devices/:id/revoke` (repeat revocation is idempotent), and `POST /v1/owner/mock-resume` with `{"confirm_simulation_only":true}`. Owner token stays outside the APK. Device list contains no hashes. Emergency stop pauses schedules in the same batch that cancels/marks uncertain jobs and fences worker. Mock resume never re-enables old schedules or requeues cancelled jobs. In-flight permission loss is quarantined, not reported as success.
- Provision review emits non-secret `bootstrap.sql` in addition to existing configuration/profile files. First seed is paused, same ID rerun does not reset mode or pause, different ID is rejected by migration 0008. It does not provision resources.
- Offline backup now distinguishes schema 7 and 8. Restore accepts schema 7 and adds migration 0008 in new staging; old credentials/leases/sessions remain disabled per previous restore policy. No automatic D1/R2 upload/download.
- CI adds Python 3.11 for a real local HTTPS integration test. Node starts a loopback HTTPS server with a temporary self-signed certificate trusted by the test worker only; launches the standalone Python entrypoint; verifies lease, claim, start, result, one completed attempt and zero `sent` jobs; graceful SIGTERM. No TLS validation bypass or external network connection. This is still a SQLite-backed mock delivery test, not D1/R2 or Telegram acceptance. Requires openssl, Node 22, TypeScript 5.8.3, Python 3.11+ in the runner.

## Actual executed checks
- `npm ci --offline`, `npm test` (includes `tsc` and Node test runner): 33 API/integration tests passed, including the loopback HTTPS Python integration; zero failed or skipped. See `edge-test-v150.txt`.
- `python -m unittest discover -s tests -v`: 23 passed; zero failed or skipped. See `worker-test-v150.txt`.
- Combined 56 tests; older V1.4 cross-language signature result is historical, not counted again.
- Android SDK/Gradle and Docker unavailable; APK builds, emulator, physical Android, containers and GitHub Actions not executed. No D1 or R2 provider tests. No performance/soak/quota evidence.

## Original mandatory acceptance matrix — current evidence
| Gate | Status | Remaining mandatory work |
|---|---|---|
| A01 Native client | Partial, not built | Offline cache, theme/language persistence, accessibility, responsive and p95 tests |
| A02 enrollment/device | Partial local tests | Passkey/MFA, signed pairing issuer, rate limiting, complete Android QA |
| A03 Telegram authorization | BLOCKED / NOT IMPLEMENTED | Secure direct worker challenge channel, authorized OTP/2FA integration, live vault transport and revocation verification; no credentials collected |
| A04 groups | Mock tests only | Real authorized group sync, migration mapping and actual permissions |
| A05 media | Mock tests only | Actual D1/R2, interrupted upload recovery, MIME-content validation, real media delivery |
| A06 queue | Local and loopback tests | D1 concurrency, actual Telegram delivery and FloodWait, timezone/retry/load acceptance |
| A07 commercial | Partial offline/local | Central integration, entitlement enforcement, MFA, expiry/revocation acceptance; disabled |
| A08 backups | Local staging tests | Automatic cloud exports, R2 recovery, key/registry reconciliation |
| A09 portable worker | Standalone loopback passed | Docker ARM64/AMD64, RSS/CPU/disk, live worker resource testing |
| A10 provisioning | Offline only | Actual protected resource provisioning, rollback and release/backup workflows |
| A11 quota | Partial bounds | Actual provider quotas, pressure control, load/24h soak |
| A12 security | Partial local tests | Full security review, auth fuzz, dependency/secret scan, SBOM, Android and deployed D1/R2 testing |

The source remains gated and must not be deployed as a production Auto Poster. No additional feature phase is a substitute for completing A03 and A06 with authorized live integration and building the actual Android application. Free hosting, 512 MiB capacity, delivery performance and absence of defects are not guaranteed. The supplied original documentation remains authoritative, including requirement for a single final complete source ZIP once acceptance is met.
