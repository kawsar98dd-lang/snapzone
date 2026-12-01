# 08 — Engineering phases and release acceptance

| Phase | Output | Gate |
|---|---|---|
| 1 | monorepo, contracts, migrations, CI | clean checkout builds with mock config |
| 2 | authorization and session vault | mocked flows + real Telegram login gate after deploy |
| 3 | group sync, post, media, queue | unit/integration, permission checks, retry state machine |
| 4 | native Android UI | debug/release build, emulator + physical Android QA |
| 5 | commercial license/payment/provisioning | independent deployment test, expiry and revocation |
| 6 | portable worker, resource guard | ARM64/AMD64 build, 512 MiB cap soak test |
| 7 | backup and recovery | export/restore staging with disabled sends |
| 8 | security and release | all mandatory tests, signed APK workflow, final ZIP |

## Acceptance test matrix (mandatory)
- A01 cached dashboard offline, stale label, BN/EN and theme, small screen + font scaling; p95 metrics measured.
- A02 enrollment token replay/expiry rejected; deployment switch purges cache; refresh/revoke tested; APK contains no secret.
- A03 authorized Telegram connect, optional 2FA, timeout/invalid challenge, revocation, session encryption round trip; no OTP/2FA in durable store or logs. Live tests explicitly pending until owner's environment.
- A04 group numeric ID stable on rename, migration mapping, permission loss, removed group, pagination, no unauthorized destination selection.
- A05 text/photo/video/album, bounded media, MIME mismatch, oversized file, interrupted upload, cross-deployment access denied, R2 disabled text-only.
- A06 parallel atomic claim, same idempotency key, recurrence across timezone, worker crash before send vs during send, FloodWait, duplicate guard, cancel/pause/edit, missed jobs, no false success. Test on D1 local and deployed D1 before production.
- A07 personal entitlement, commercial expiry, tampered signature, stale token, payment replay, owner authorization, read/export after expiry.
- A08 encrypted backup manifest checksum, missing key failure, wrong deployment rejection, restore revocation registry, media missing, migration with old worker stop.
- A09 docker build/run ARM64/AMD64 and standalone runtime; 512 MiB peak, CPU and temp disk limit; adjust concurrency without APK change.
- A10 provision dry-run and rerun idempotency, failed partial setup recovery, no secret in CI logs; production approval required.
- A11 quota exhaustion D1/API/R2, no tight retry loop; idle polling math; app clear status and no silent bill promises.
- A12 dependency scan, secret scan, auth fuzz, request size bounds, malicious media URL, cross-customer IDOR and scoped tokens, root-host risk disclosure. No public buckets or plaintext sessions.

## Load and reliability
Use synthetic Telegram adapter, at least three scenarios (idle, representative, burst); record active accounts, destination count, jobs/min, media distribution, network latency, CPU, RSS, queue lag, p95, success rate. 24h synthetic soak if environment allows; 30-day personal live observation recommended before paid customers. Test 1 deployment and multiple isolated containers competing for CPU. Resource capacity cannot be inferred from RAM alone. Stop selling if queue latency or provider quota exceeds target.

## Definition of done
Source ZIP from clean tree, no real secret, no generated sensitive logs, dependencies pinned, Gradle wrapper + lockfiles, migrations, contract, templates, all workflows, Bengali Android deployment guide and troubleshooting. Tests executed in environment reported as pass/fail/skipped/not run, commands and evidence included; no invented GitHub Actions pass. Signed production APK only if authorized signing material exists; otherwise provide buildable source + debug/test artifact if possible. External live tests are distinct from local unit/emulator tests. No production-ready label until actual mandatory gates passed. Critical blockers must remain explicit, not hidden behind mock success. No code deployment in documentation/coding phase unless requested.
