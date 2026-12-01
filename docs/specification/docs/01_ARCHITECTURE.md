# 01 — Product and architecture

## Scope and non-goals
One owner/customer per deployment; multiple deployments can share compute but never share sessions, databases or worker credentials. One master codebase, no per-customer forks. Personal deployment uses the same code as commercial. Bangla default; English option; Asia/Dhaka display timezone. Authorized group/channel posting only; no unsolicited messaging, mass joining, account rotation to bypass limits, scraping membership or bypassing Telegram controls. No desktop or web control surface required. No arbitrary remote shell in the app. Hosting provider choice deferred; Oracle or any permitted free/paid host is an operational choice only.

## Trust boundaries and data flow
```
Customer APK (one enrolled workspace, local Room cache)
       | HTTPS / customer access token
Customer Edge API (Cloudflare Worker, Hono)
       | D1 binding: metadata, schedules, leases, encrypted secrets
       | R2 binding: private media, encrypted exports
       ^ HTTPS / scoped worker credential (outbound from host)
Isolated Python worker (one deployment; Telethon)
       | Telegram authorized client connection
Telegram groups/channels (explicitly allowed destinations)

Owner maintenance APK/CLI-free CI controls -> central License API + separate D1
Customer Edge API -> signed entitlement validation (public verification key)
GitHub Actions -> signed APK, edge bundle, portable worker release
```
License service has no Telegram session, media or customer message contents. Shared VPS administrator is a privileged trust boundary; containers reduce accidental cross-customer access, not protection against host root. For customers requiring stronger isolation use separate VM/host. Worker initiates connections; no public inbound worker port necessary. Cloudflare handles public API, not persistent MTProto connections. D1 is accessed through bound edge API, not a raw external SQL port. R2 media uses streaming transfers or short-lived signed object URLs; object names scoped to deployment.

## Modules and source layout (mandatory)
```
android/                    # customer + optional owner flavor, shared UI
  app/ core/ data/ domain/ feature-*/
edge-api/                  # Hono TypeScript, D1/R2 bindings
worker-engine/             # Python package, async client, scheduler executor
license-api/               # separate minimal control plane
contracts/                 # OpenAPI, schemas, error codes
migrations/                # numbered forward-only D1 migrations
infra/                     # wrangler templates, Docker, compose, standalone
scripts/                   # provision, verify, backup, release (CI invokable)
tests/                     # unit, contract, integration, load, security
.github/workflows/         # PR CI, staging, deploy, APK, backup
 docs/                     # operator guide, known limitations, evidence
```
No hardcoded deployment ID, URL, provider name or credentials. Versions pinned via lockfiles/Gradle wrapper/requirements lock. API contract version v1; release version SemVer. Support ARM64/AMD64, standard Linux with outbound HTTPS and Telegram access. Android minSdk 26 proposed (confirm device compatibility); target current supported Android SDK at coding time. One signed APK, pairing code locks active workspace; changing workspace requires explicit reset/logout and cache purge.

## Requirements IDs
A01 native dashboard and navigation; A02 one-workspace enrollment; A03 customer authorization and disconnect; A04 authorized group sync; A05 templates + media; A06 scheduling + delivery logs; A07 subscriptions; A08 backup/recovery; A09 portable worker; A10 owner provisioning; A11 quota and resource protection; A12 CI/release/security. All mandatory unless explicitly optional (FCM, owner APK UI after minimum owner management workflow, QR when supported). Owner operations can be delivered initially as GitHub Actions/manual owner enrollment workflow without a second public dashboard.

## Decisions to revisit
Use D1/R2 because of low operational burden; not a general multi-tenant database. Keep optional interfaces for media/host portability, do not implement unnecessary alternate DB in V1. No automatic failover without available standby compute. No provider resource guarantee or commercial permission assumed. Source implementation starts with mocked service contracts and test fixtures; external credentials not requested until deploy/live acceptance.
