# 02 — Android native product specification

Kotlin, Jetpack Compose, Material 3 custom theme, MVVM, unidirectional state, coroutines/Flow, Retrofit/OkHttp, Room, DataStore, Keystore-backed token protection, WorkManager only for local sync/notifications (not cloud posting). Hilt or simple explicit DI; prefer small dependency graph. Offline-first reads with freshness timestamp, online-only sensitive writes. Cache per workspace; clear on logout, revocation, switch. Never cache Telegram session, OTP or 2FA. No secret in APK, debug log, clipboard automation, screenshot or analytics. Disable screenshots on sensitive screens where practical; secure input and accessibility remain usable.

## UI map and behaviors
| Screen | Required states / behavior |
|---|---|
| Setup | Enter deployment URL or signed one-time pairing token; validate issuer, HTTPS and deployment ID; show data-use consent; no self-registration across deployments |
| Home | Account/group totals, next due job, subscription, health; stale badge if offline; prominent create post; no fabricated stats |
| Accounts | Connect, pending status, 2FA if requested, retry after explicit error, disconnect/revoke; masked phone; no operator access to auth fields |
| Groups | Sync on demand, last sync, search/filter, stable IDs; explicit opt-in destination; permission and migration warnings |
| Posts | Text, photo/video/album, preview, group/account picker, immediate or scheduled; explicit confirmation; draft local until server acknowledges |
| Schedule | Calendar/list, timezone, recurrence, pause/resume, edit/cancel; missed-run policy preview |
| Templates | Create/duplicate/edit/delete, media references, use as draft |
| Activity | Per-destination queued/sent/failed/uncertain; actual timestamps and reason; safe retry only |
| Analytics | Counts by status and date, no fabricated engagement metrics; pagination |
| Subscription | Active/expiry/grace, renewal instruction and payment reference; customer sees only own payment |
| Health | Worker heartbeat freshness, queue lag, RAM/CPU if available, API status; no secrets or stack traces |
| Backup | Customer data export, revoke/disconnect, retention information; no plaintext session export |
| Settings | Language, theme, notification preference, timezone, device revoke, update, support |

Navigation: bottom Home / Posts / Schedule / Profile; Accounts & Groups quick actions. Bengali typography test, 48dp touch targets, screen-reader labels, reduced motion, contrast, small-screen layouts, font scaling. Design palette deep navy, blue accent, green success, amber warning, red error; use actual status not decorative warnings. Light/dark/system theme. Loading skeleton only on initial fetch, show cached data instantly; pull-to-refresh, retry inline. Optimistic updates only for reversible operations; schedule creation success requires backend commit. User presses once, idempotency key prevents double submit. Notifications default in-app; optional FCM. If FCM absent, app builds and all posting functions work. App update checks signed manifest/version; OS confirms installation, same APK signing certificate required.

## Owner controls
Separate owner-only flavor or CI workflows with protected credentials: provisioning, license renew/revoke, payment verification, global version manifest, aggregate health, audit export. Owner cannot view customer OTP/2FA, decrypted session, private message contents. No general-purpose shell or unrestricted DB access in UI. Server validates every owner request, not UI role alone.
