# 09 — References and revision log

Reference baseline checked 2026-11-30; recheck at actual deployment. Product specifications and performance targets are engineering proposals, not measured results.

- Cloudflare D1 limits: https://developers.cloudflare.com/d1/platform/limits/
- D1 daily enforcement: https://developers.cloudflare.com/changelog/post/2026-09-01-d1-free-tier-limit-enforcement/
- D1 pricing and quota: https://developers.cloudflare.com/d1/platform/pricing/
- D1 backup: https://developers.cloudflare.com/d1/reference/time-travel/
- D1 export: https://developers.cloudflare.com/d1/best-practices/import-export-data/
- Workers limits: https://developers.cloudflare.com/workers/platform/limits/
- R2 pricing: https://developers.cloudflare.com/r2/pricing/
- R2 setup: https://developers.cloudflare.com/r2/get-started/
- Telegram API terms: https://core.telegram.org/api/terms
- Telegram authorization: https://core.telegram.org/api/auth
- Telegram application registration: https://core.telegram.org/api/obtaining_api_id
- Telegram login identity vs client auth: https://core.telegram.org/bots/telegram-login
- GitHub Actions billing: https://docs.github.com/en/actions/concepts/billing-and-usage

Known limitations: no hosting account created or tested; no guarantee of provider free capacity/365-day availability; R2 subscription may need billing and incur charges; no confirmed live authorization; 512 MiB target untested; no guarantee of duplicate-free external delivery; shared host root can access runtime secrets; actual owner operations may require initial host setup. Final provider choice deliberately deferred. Source name, package ID, minimum SDK and default operational settings proposed, not user-finalized brand decisions.

Version 1.0.0 — initial clean-slate specification; single customer per deployment, shared compute, Cloudflare D1/R2, portable worker, optional FCM. Future updates require numbered ADR/change note, migration impact, API compatibility, tests and rollback plan. Do not silently replace architecture or reuse legacy code.
