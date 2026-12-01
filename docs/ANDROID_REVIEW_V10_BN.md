# V10.0 — Android Review Source Edition

## কী পরিবর্তন হয়েছে
- V9.0-এর সমগ্র source tree ও 0001–0014 migration সংরক্ষিত। কোনও deployment বা live Telegram send হয়নি।
- অ্যাপ পুনরায় চালুর সময় enrolled workspace dashboard স্বয়ংক্রিয়ভাবে লোড; dashboard/analytics-এ প্রকৃত API counters; কোনো mock success নয়।
- টেমপ্লেট তৈরি, rename, version-checked delete; মূল draft অপরিবর্তিত। Post editing-এ optimistic version, already scheduled draft lock বজায়। Android POST aliases একই server authorization/entitlement/validation path ব্যবহার করে। Customer entitlement ছাড়া template delete-ও বন্ধ।
- Account/group overview এবং posting selector-এ cursor pagination; API-তে target opt-in এবং সীমা অপরিবর্তিত। Schedule ঢাকা সময় ও এক বছরের সীমা যাচাই।
- HTTPS origin, cursor এবং session storage validation; rotated session-এর deployment identity check; refresh-এ একই idempotency key ও If-Match header। Network failure হলে পুনরায় পাঠানোর আগে Activity যাচাইয়ের সতর্কতা। এটি across-restart idempotency guarantee নয়।
- Profile: server device logout এবং স্পষ্ট সতর্কতাসহ আলাদা local forget। Local forget সার্ভার token বা Telegram session বাতিল করে না।
- Debug APK package `com.nativeautoposter.pro.dev`; staging `com.nativeautoposter.pro.staging`; final package `com.nativeautoposter.pro`। পৃথক launcher labels। Debug review artifact-এ signature check, package check এবং SHA256SUMS.txt। Production signing workflow V9.0 থেকে সংরক্ষিত ও gated।

## Android ফোন দিয়ে পরীক্ষামূলক APK পাওয়ার ধাপ
1. ZIP extract করুন। ভেতরের Native_AutoPoster_PRO_source ফোল্ডারের **contents** (hidden `.github`-সহ) নতুন বা বিদ্যমান private GitHub repository-র root-এ দিন। কোনও secret, keystore, session বা `.env` commit করবেন না।
2. GitHub > Actions > Development CI > Run workflow (default branch)। Android job SDK 35, JDK 17, Gradle 8.10.2 দিয়ে debug build, lint ও JUnit চালানোর জন্য configured। সফল হলে `development-debug-apk` artifact পাবেন। Workflow এখানে চালানো হয়নি; Android build fail করলে Actions log থেকে ঠিক করতে হবে।
3. Artifact ZIP extract করে APK এবং SHA256SUMS.txt নিন। এই test APK স্বয়ংক্রিয় debug key দিয়ে signed; স্থায়ী production key বা secrets লাগবে না। এটি development-only এবং debuggable। CI runner-এর key পরিবর্তিত হতে পারে; একই `.dev` package-এর পরবর্তী build install না হলে local test data হারানোর বিষয়টি বিবেচনা করে পুরনো .dev app uninstall করতে হতে পারে। পুরনো V9 debug package ও staging replace করবে না।
4. ফোনে trusted artifact থেকে install করুন। Staging API HTTPS URL ও একবারের workspace pairing token ব্যবহার করুন; কোনও OTP/2FA সাধারণ API বা bot-এ দেবেন না। Test workspace ব্যবহার করুন, production data নয়।
5. Test checklist: pairing, restart dashboard, BN/EN, profile/logout, invalid network, draft create/edit and stale version, template create/rename/delete, demo account sync, paged group selection, schedule invalid/past time, media draft, job history, receipt. Demo never sends real messages. Personal owner lab remains debug-only, single configured owned channel, default disabled, independently unverified. No arbitrary account/group access. Use only your own trusted worker for owner lab and follow original documented limitations.
6. Non-debuggable staging APK-এর স্থায়ী key setup ও signing instructions: docs/APK_PREPARATION_V9_BN.md। Production gate intentionally blocked; do not bypass.

## Local evidence (fresh run)
- 67 TypeScript/SQLite integration tests (2 new; includes optimistic alias and entitlement checks).
- 124 Python tests.
- 15 pure Kotlin JVM smoke cases (ClientRules only, not Compose or Android runtime).
- Workflow YAML/shell syntax and Android XML parsed. JUnit Android test source added but not executed via Gradle locally.
- No Android SDK, Gradle, Docker or Telethon available locally. Actual APK build, signature, physical device, Cloudflare, Telegram and GitHub Actions not executed. No APK binary included. No claim of zero bugs.

## Remaining source-level blockers (not merely live tests)
Multi-account live session engine, complete authorized group sync, production personal login UI, commercial delivery, full offline cache/Android architecture and production acceptance remain incomplete. Personal authorization stays debug-only. One configured personal account/owned channel restriction unchanged. All 12 production gates blocked. This is a full project source archive for review, not a feature-complete or production-ready source. See docs/release-gate-v1000.json and raw logs.
