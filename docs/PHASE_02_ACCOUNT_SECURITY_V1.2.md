# Major Phase 02 — Account lifecycle and secure connection prerequisites (1.2.0-dev)

## Delivered
- Additive 0005 migration: terminal local revocation, encrypted-vault deletion, revocation registry, target disabling, pending job cancellation, in-flight uncertainty, affected schedule pause, stale resume guard. Existing data retained. If a schedule has multiple accounts, revocation pauses the entire schedule intentionally for manual review.
- Authenticated readiness endpoint `/v1/accounts/connection-readiness` reports mock worker lease status separately from blocked Telegram authorization. `/v1/accounts/{id}/detail` reports group counts and last 20 demo sync runs; no credentials or unrelated dialog data.
- Demo synchronization now models permission loss and recovery. Stable peer IDs; re-enabling requires explicit opt-in. Database triggers prevent stale target insertion and stale enable requests. New sync history records only fixture counts and time. No real group discovery.
- Android BN/EN readiness, account details, sync history, permission loss simulation and local revocation confirmation source. Does not request OTP or 2FA.
- Offline AES-256-GCM v2 envelope keyring, key ID and deployment/account binding, mock key rotation and old-key retirement. The existing v1 primitive remains unchanged. This is a tested library only, not a wired live session vault or production restore/rotation service. Revocation is passed by caller in this library; database triggers independently reject revoked vault entries. No live credentials were used.

## Validation
Node 22.16.0 local SQLite adapter, Python 3.13.5. See edge-test-v120.txt and worker-test-v120.txt for actual output. The existing test suite is preserved with migration 0005 applied. Android compilation, device tests, Cloudflare D1/R2, live Telegram, Docker images, GitHub Actions, provider uptime and commercial operation are NOT verified. No deployment attempted. Android build tooling and Docker absent. This release is NOT production ready.

## Major blocker / decision record
The original engineering security specification requires explicit consent, an authenticated short-lived protected channel to an authorized worker, no credential persistence, and validated Telegram authorization/revocation. No validated transport/client integration or real Telegram test account is available in this environment. No OTP/2FA collection, session import, live login, real group sync or live posting is implemented; existing live endpoints still fail closed. Do not infer that a worker heartbeat is Telegram authorization. Local account revocation is not Telegram server-side logout. In a real deployment, users must verify official Telegram Devices revocation separately. Never use real secrets to test these fixtures.

## Remaining major acceptance work
1. Validate authorized Telegram integration and secure transport on supported infrastructure, including 2FA, cancellation, reconnect, expiry and actual revocation; no credential collection in the control plane.
2. Integrate validated live group permission sync, session lifecycle and restricted delivery only after authorization acceptance. Test actual rate limits and uncertain delivery handling.
3. Build Android and run device tests; validate D1 migrations and R2, container builds and CI. Complete commercial entitlement, payment, backup/restore and final audit.

Apply 0005 only to a test copy after 0001–0004. Keep DEV_MOCK=false by default. No production deployment or sale.
