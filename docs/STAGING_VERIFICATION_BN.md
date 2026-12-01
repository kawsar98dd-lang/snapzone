# V2.1 pilot — receipt safety and staging verification (not a production release)

এই ZIP পূর্ববর্তী V2.1.0-এর সংশোধিত সম্পূর্ণ সোর্স। নতুন ভার্সন নম্বর দিয়ে মূল অসম্পূর্ণতা ঢেকে রাখা হয়নি। ব্যক্তিগত Telegram login, MTProto connector, 2FA, personal group sync এবং live media এখনো নেই। এটি ব্যক্তিগত অ্যাকাউন্টভিত্তিক সম্পূর্ণ সফটওয়্যার নয়। Commercial delivery এবং production release gate বন্ধ রয়েছে।

## Implemented changes
- Migration 0011 adds a delivery-disable decision, recorded atomically with the worker receipt. Uncertain outcome and provider cooldown also disable the target; pending jobs are blocked by existing triggers. Result acknowledgement no longer requires a separate target-disable request. Re-sync and fresh opt-in are required before another eligible send. Existing in-flight network race after final authorization cannot be eliminated.
- Authenticated job and attempt endpoints expose the stored Telegram message ID. Android Activity source shows the ID, but its APK is unbuilt.
- Offline backup restore accepts schemas 7–11 and upgrades to 11 without enabling delivery. Apply migration 0011 along with all earlier migrations; never mix the updated worker/API with an old DB schema or old worker. For an existing staging deployment, stop worker and pause delivery, back up, migrate, then deploy matching API/worker before authorized resume. No production migration has been performed.
- `scripts/staging_preflight.py` is a read-only staging check; it verifies configured mode, reported worker lease, enabled channel, optionally matching stored job and attempt receipt. It cannot independently verify Telegram delivery, worker identity, cloud concurrency, or production readiness. Recent job/group lists are bounded; absence fails the check, not proof of non-delivery. Manual comparison with actual channel post is still mandatory.

## Actual validation
- `npm ci --offline` and `npm test`: 44 passed, 0 failed (TypeScript compile, SQLite API harness, local integration). Raw log `edge-test-receipt-safety.txt`.
- `python -m unittest discover -s tests -v`: 36 passed, 0 failed (including staging checker fake responses, offline backup, worker mock). Raw log `worker-test-receipt-safety.txt`.
- No Telegram requests, real D1/R2, Android APK, Docker, GitHub Actions, cloud deployment, or customer credentials used. Telethon is not installed in the execution environment. Gradle and Android SDK are absent. Production gate intentionally remains blocked. Existing 12 original acceptance blockers remain.

## Controlled test only
Follow `LIVE_PILOT_RC_BN.md`, with migrations 0001–0011 instead of 0001–0010. Do not use a personal account or customer deployment with this pilot. If you already have a staging API origin and a temporary enrolled-device access token, a trusted local or CI execution environment can run the read-only checker. Store the token privately in `STAGING_ACCESS_TOKEN` environment variable; never in source, output logs, chat, or APK. Do not export the app's protected credentials merely to run this optional checker.

```
python scripts/staging_preflight.py --origin https://YOUR-STAGING-HOST --chat-id=-1001234567890
python scripts/staging_preflight.py --origin https://YOUR-STAGING-HOST --chat-id=-1001234567890 --job-id YOUR-JOB-UUID
```

The numeric ID above is a placeholder; use only your own authorized private test channel. The script does not send messages or provision resources. Exit 0 means scoped checks passed, not production-ready. Exit 1 means a check failed, exit 2 means configuration/API unavailable. No real credentials or host setup was needed to produce this source.

## Next mandatory work (not delivered)
Direct first-party personal MTProto authorization on an owner-controlled worker, explicit consent, short-lived protected challenge transport, no OTP/2FA persistence or forwarding, encrypted session vault integration, Telegram-side disconnect, explicitly authorized destination sync and bounded text/media delivery. Official Telegram docs describe third-party code-delivery restrictions: https://core.telegram.org/api/auth . No guarantee of SMS/OTP availability. Validate on Telegram test DCs before real owner acceptance. This is an implementation gap, not only missing live test evidence. APK, commercial entitlement enforcement, cloud backup and production gates also remain unresolved.
