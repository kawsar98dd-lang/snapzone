# Major Phase 03 — Delivery reliability and scheduler observability (1.3.0-dev)

## Actual changes
- A new worker generation recovers old leased jobs before their individual lease expires, with fresh attempt IDs. Old in-flight sending jobs are quarantined as uncertain, not automatically sent again. Late results with expired job or worker leases are rejected. Repeated acknowledgement of the same recorded outcome is safe under the current worker fence; conflicting outcomes are rejected. This is mock-only; `sent` is still forbidden.
- Worker retries only result acknowledgements once for transient transport/selected 5xx failures, never delivery or start. HTTP 4xx is not retried. A lost start response remains uncertain; no automatic delivery replay. Configured idle polling is now honored with separate heartbeat waits up to 45 seconds. API response size/shape checked.
- Cron records each examined occurrence in additive `schedule_runs` with outcome and job count, inside the same transaction as job materialization and advancing the schedule. Missed runs are skipped (120-second grace), not replayed. Invalid persisted rules are paused with a version bump rather than blocking other schedules. Disabled targets create no jobs. Max 20 due schedules per invocation; larger backlogs drain on later invocations. History records the examined occurrence, not every skipped interval.
- Authenticated `/v1/scheduler/runs` (latest 100 records) and expanded `/v1/system/health` expose due, expired in-flight, uncertain, simulated and overdue counts. Worker online is lease-based, not Telegram connectivity. Android BN/EN schedule history and health screen source updated. All current mock results remain `failed/MOCK_ONLY` in the legacy job schema and are separately counted as simulated; never live success.
- Additive migration 0006 preserves existing jobs, schedule rows and account data. Package/app versions incremented, original specification and historical reports retained.

## Reproducible validation
- Node 22.16.0, TypeScript 5.8.3: `npm ci --offline` and `npm test` (24 passed, 0 failed; Node SQLite test adapter, NOT actual D1).
- Python 3.13.5: `python -m unittest discover -s tests -v` (15 passed, 0 failed). Includes isolated worker error tests and upgrade preservation. Tests are regression fixtures, not real Telegram/network/load tests.
- See `edge-test-v130.txt` and `worker-test-v130.txt` for actual command output. No Android SDK/Gradle, Docker or authorized live test environment is available. No deployment, GitHub Actions execution, APK build, actual Cloudflare D1/R2 test or real Telegram delivery occurred. No measured production latency, memory, uptime or free-tier guarantees.

## Explicit decisions / blockers
- Phase 03 is a **development reliability release**, not the planned live posting acceptance release. The original handoff requires safe gating until live authorization can be validated. No live account login, OTP/2FA capture, session import, live permission discovery, live media download/upload or Telegram send adapter is enabled or implemented. Do not change DEV_MOCK to bypass this. Commercial mode is still gated; backup/restore and release automation incomplete.
- Previous deviations remain: Fetch-native API in place of Hono, no full Android dependency lock/Gradle wrapper, no production D1 concurrency or queue load tests, no full quota/retention control. `schedule_runs` has no automated retention yet; evaluate storage usage before release. History uses epoch seconds/Asia-Dhaka and reports one examined occurrence per cron advancement. The worker still uses sequential claim-one mock execution; no production throughput claim. Uncertain jobs require review and are not automatically requeued.
- Apply migration 0006 only to a test copy after 0001–0005. No destructive migration. Preserve existing backups and test actual D1 separately.

## Release gates remaining
1. Validate secure user-controlled Telegram authorization, real revocation, session vault integration and explicitly authorized destinations. Implement/verify actual restricted delivery and media lifecycle only after that gate.
2. Build and test APK on Android; verify actual D1 migrations and transaction semantics, R2, Docker AMD64/ARM64, worker memory/CPU, and CI.
3. Complete commercial entitlement, manual payment verification, backup/restore and release automation. Independently verify security, failure recovery, rate limits, resource quotas, consent and final production acceptance.

Do not deploy or sell this development archive as a working live auto poster.
