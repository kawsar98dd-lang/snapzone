# Native Android Auto Poster PRO — Engineering Pack
**Version:** 1.0.0 | **Edition:** Clean-slate, Single Customer / Shared Compute | **Date:** 2026-11-30

এই প্যাকেজটি নতুন সফটওয়্যার তৈরির authoritative specification। এটি source code বা deploy করা application নয়। পুরোনো project, DB, session, ZIP বা migration ব্যবহার করা যাবে না। নামটি working name; coding-এর আগে পরিবর্তনযোগ্য।

## এখন কী করবেন
1. নতুন coding chat-এ এই ZIP দিন; `HANDOFF_PROMPT.md` কপি করুন।
2. প্রথমে সম্পূর্ণ source build করুন; local mocks/emulators ও CI দিয়ে পরীক্ষা করুন। বাস্তব account/hosting এই পর্যায়ে লাগবে না।
3. Source ZIP পাওয়ার পরে `docs/07_DEPLOYMENT_ANDROID.md` অনুসরণ করুন। Cloudflare-এর D1/R2/Worker, Telegram API, universal worker এবং APK signing setup একবার করবেন।
4. প্রথমে নিজের deployment; live authorization, approved group test, restart/recovery ও load test সফল হলে customer edition চালু করুন।

## Architecture lock
Native Android (Kotlin/Compose) → customer-specific Cloudflare Worker (TypeScript/Hono) → private D1/R2 → one isolated Python/Telethon background worker per deployment. Workers may share a Linux VPS; each has its own credentials, key and resource quota. Universal host; Docker ARM64/AMD64 or standalone Python. 512 MiB initial worker target; configurable. One APK codebase, one workspace per activation. Personal license bypass only by server-side deployment policy. Customer subscription enforced centrally through signed entitlements. Optional FCM. No Telegram control bot, Mini App, web dashboard, interactive terminal feature, legacy code, Neon or external database in v1.

## File map
- `docs/01_ARCHITECTURE.md` — product scope, topology, decisions, module responsibilities
- `docs/02_ANDROID_UI.md` — screens, native UX, caching, onboarding
- `docs/03_API_SECURITY.md` — API contract, identities, security, Telegram connection
- `docs/04_DATA_SCHEDULER.md` — data model, jobs, concurrency, retry
- `docs/05_WORKER_PERFORMANCE.md` — portable deployment, RAM/CPU, media, free quotas
- `docs/06_COMMERCIAL_BACKUP.md` — subscriptions, customer generation, backup, rollout
- `docs/07_DEPLOYMENT_ANDROID.md` — phone-first manual setup and automation
- `docs/08_QA_RELEASE.md` — implementation phases, acceptance gates, Red Team
- `docs/09_SOURCES_CHANGELOG.md` — reference links, assumptions, revision rules
- `spec/api-contract.md` — route matrix and data conventions
- `spec/schema.sql` — illustrative executable SQLite schema baseline, to be validated in actual D1
- `templates/deployment.example.json`, `templates/worker.env.example`, `templates/wrangler.example.jsonc` — placeholders, no secrets
- `HANDOFF_PROMPT.md` — next coding session instruction

**Zero-cost is a target, not a guarantee.** Hosting availability, provider terms, R2 subscription/billing, capacity and Telegram authorization must be checked at deployment. No live tests performed in this documentation phase.
