# 07 — Android-only deployment: minimize external work

## Before coding: nothing to create externally
Build source locally in development environment with mocked Telegram, Miniflare/Wrangler local D1/R2, fake FCM, test signing. Do not require actual Cloudflare IDs, paid host, APK keystore, live Telegram credentials or owner credentials to implement and test. Document placeholders and exact commands. Provide one full source ZIP and validation report; do not deploy without owner approval.

## After receiving source — manual actions (phone Chrome)
| Order | Where | Human action once |
|---|---|---|
| 1 | github.com | Create private repo; upload source via supported phone workflow; check Actions enabled and budget |
| 2 | dash.cloudflare.com | Login; verify Free plan, account ID; create scoped deploy token; enable R2 if possible (may require billing; do not authorize charges blindly) |
| 3 | my.telegram.org | Obtain own application API ID/hash subject to Telegram terms; keep private; no external OTP services |
| 4 | chosen worker host | Confirm RAM, storage, continuous Python/Docker, network, commercial terms; create server/container; paste scoped runtime env |
| 5 | GitHub Secrets | Set deployment token and signing material; protected environment; owner approval for production |
| 6 | GitHub Actions | Run provision/deploy workflow, then release APK and worker bundle; read summary (no secrets) |
| 7 | Android | Install signed APK from trusted release, enroll via one-time code, test customer authorization and approved private test group |

No specific worker provider required. Docker-capable VPS may need initial SSH setup; phone browser console or authorized administrator is required if host lacks a web deployment interface. The product has no interactive terminal; infrastructure provisioning can still require host setup. Do not claim fully terminal-free VPS setup without confirming provider tools. No Firebase account needed unless notifications enabled.

## Cloudflare manual fallback if provisioning workflow unavailable
Dashboard > Workers & Pages create Worker; Storage & Databases > D1 create `ap-<id>-db`; R2 create private `ap-<id>-media` (or text-only). Bind `DB` to D1, `MEDIA` to R2. Create separate central license worker + D1 if commercial rollout; personal can start without central service. Copy actual IDs into protected deployment config. Workers secrets set via dashboard or protected CI. Do not expose account-wide global API key. Least-privilege API token permissions scoped to account: Workers Scripts write, D1 write, R2 write only if provision needed; add route permissions only if custom domain used. Consult current provider token permission names. Use `workers.dev` HTTPS by default.

## Automation workflows to implement in source
- `ci.yml`: pull request unit/contract/emulator tests, lint, type checks, Python tests, Android debug build; no prod secrets.
- `provision.yml` (`workflow_dispatch`): input deployment slug, profile, dry-run default, R2 enabled flag; validate quota + unique slug, create missing resources idempotently, record IDs in manifest, apply migration, deploy API, verify health. Never delete/recreate existing database on rerun. Refuse if conflicting resource ownership. License setup separate. Secrets generated via secure mechanism and passed directly to protected secret stores; do not print activation credentials or token to public logs. One-time activation delivered via authenticated channel.
- `release.yml`: protected tag, tests, Android release signing, ARM64/AMD64 image or worker archive, checksum/SBOM, version manifest. No plaintext keys in artifacts.
- `backup.yml`: protected scheduled export with encryption and retention; summary only. Disable posting on restored staging.
- `upgrade.yml`: choose deployment/version, backup, migrations, deploy, smoke test, rollback guidance; no cross-deployment secrets.

CI commands developer must integrate (examples, not commands to run now): `npm ci`, `npm run test`, `npx wrangler d1 migrations apply <database> --remote`, `npx wrangler deploy --config <generated-config>`, `python -m worker_engine`, `./gradlew assembleRelease`. Use lockfiles, pinned tested dependencies, pinned action SHAs; actual generated workflow must work without editing sources. Protect environment approvals.

## Worker setup
Universal release supports Docker Compose (`docker compose up -d`) and standalone Python (`python -m worker_engine`). Requirements lock + startup instructions; install dependencies in CI or host as supported. Configure template env with API base URL, deployment ID, scoped credential, encryption key, own Telegram application credentials, RAM profile. No DB password/R2 master key in worker. Health validates network, memory, time, API version and lease. Run dry-run first, activate after smoke. Oracle shared host: one container per deployment, unique env and limits, no Docker socket access. Alternative providers: same source and runtime; their terms must permit operation.

## Minimal owner checklist after deploy
- API `/v1/health` reports version; authenticated diagnostics reports D1/R2, worker freshness; public health exposes no secrets.
- Android enrollment success; customer consent; authorized group sync and test text/media.
- Schedule a test; close phone app; confirm actual delivery. Test pause, resume, revoke, restart, expired license and backup restore.
- Verify dashboard resource usage and free budgets, test mobile network and Bengali layout. Record actual evidence. Only then enable paying customer.
