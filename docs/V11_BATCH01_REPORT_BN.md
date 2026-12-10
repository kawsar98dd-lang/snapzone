# V11.0 Batch 01 — Native Engine Foundation (অসম্পূর্ণ verification)
Baseline: 50544ec66ab13a05f46e0e3e89d2c932da9e1a60; V10.5 versionCode 26। GitHub main, Development CI #12 এবং Review signing #5 একই SHA-তে success হিসেবে পুনরায় দেখা হয়েছে। এই ফল V11-এর CI নয়। নতুন source versionCode 27, versionName 11.0.0-native-foundation-dev।

## বাস্তব source পরিবর্তন
- Local mode entry (BN/EN, system/light/dark brand palette); offline demo auth steps; legacy workspace আলাদা। কোনো real credential field চালু নয়।
- AuthGate: provider-driven state, duplicate request guard, stale callback, identity verification, timeout, safe error, rate-limit block ও close।
- NativeVault: private noBackup directory, 256-bit random DB key, Android Keystore AES-GCM wrapping, atomic file, fail closed; existing workspace preferences এবং key অপরিবর্তিত। API ID/hash encrypted persistence, actual TDLib restart/revoke ও device security পরীক্ষা এখনো বাকি।
- TdlibSession: official generated Java/JNI adapter source, phone/code/password/resend/getMe/close methods; explicitly locked (REAL_AUTH_ACCEPTED=false)। Email, registration, Premium, QR/other unsupported states blocked; actual delivery method display and recovery UI pending। No real Telegram traffic, no posting code in native mode yet। Existing experimental worker credential entry is locked; source retained for historical compatibility. Legacy mock/cloud records and old API paths retained.
- Pinned TDLib 1.8.72 commit 13dc0eb1222c037858df722cb0141ec436bb23b2, OpenSSL 3.5.5 commit 67b5686b4419b4cb8caa502711c41815f5279751 (not claimed latest/security-audited), NDK 28.2.13676358, CMake 3.22.1, min API 26, arm64-v8a + x86_64. Build pipeline invokes upstream Java generation; source commits pinned; generated checksums and licenses recorded; external toolchain/annotation dependency independent checksums, security scan, reproducibility on clean runner still pending। No binary included. Native build is explicit `-PnativeTdlib=true`; ordinary builds contain no real native adapter and must not be represented as native login capable.
- New ABI/ELF verification script, CI workflow, native smoke instrumentation, pure Kotlin unit tests + host test. Explicit backup/device transfer exclusions. Existing signing workflows, package IDs, release acceptance, edge/worker, database migrations untouched.

## স্থানীয় test evidence (এই source প্রস্তুতির সময়)
- Python unittest 141 passed (138 existing + 3 alignment gate fixtures)।
- Edge npm test 68 passed; actual TS compile and Node tests।
- Pure Kotlin AuthGate host harness compiled and executed: 10 scenarios PASS।
- Shell syntax, XML and YAML parse passed; this does not establish Gradle or CI validity।
- Not run: Android Gradle/AGP, JNI build/ABI binaries/16KB APK zipalign, instrumentation emulator, signed APK, dependency vulnerability scan, physical device, screenshot/Keystore tamper/restart/live auth. Container lacks Android SDK and Gradle; direct GitHub network unavailable. Any new Actions conclusion must refer to exact new commit, not baseline.

## Security gates / decisions
- Do not enter real API hash/phone/OTP/2FA in V10.5 or this development build. Real auth switch remains false and debuggable builds refused; pilot wiring, local credential form with secure window, no saved-state, no logs, encrypted API configuration, single process owner, cancel/logout/revoke and restart tests are mandatory before real activation. Current demo is an in-memory fake state path only. Existing debug Review variant remains debug.
- Design pilot: use a dedicated non-debuggable build type with Review applicationId suffix `.review`, higher versionCode, same existing certificate only after owner approval and upgrade fixture. Never rotate key or put secrets in source. Test upgrade on dummy data/Keystore first; if mismatch keep old Review installed and use distinct pilot package with nonsecret import only; no native session transplant. Pilot build/sign workflow not implemented in Batch 01 source. Release package/signing untouched.
- Provider verified Ready+identity is separate from successful request; native credentials never routed to custom API. Unknown delivery and provider limits must not trigger blind retry; future free daily/weekly scheduler uses bounded once-occurrence remote queue, not paid recurrence. Phone offline beyond horizon cannot replenish; not a 24/7 guarantee.
- Room, posting/scheduling, WorkManager and full premium UI remain later batches. No changes to cloud deployment, D1, old schedules, permanent key, or live flags. No paid plan required by design, not a verified quota guarantee.

## পরবর্তী কাজ (Batch 01 verification, Batch 02 নয়)
1. Upload exact full change set on development branch, run Development CI and Native Foundation CI. Fix compile/lint/native build failures, measure build time and ABI size; verify source and dependency licenses/checksums and security advisories.
2. Verify actual ELF LOAD, zipalign, emulator native load and version, secure storage instrumentation, non-debuggable pilot migration and physical device security. Do not merge or sign while required gates are open. Do not trigger existing staging deploy.
3. Then V11.1: real login UI and owner private OTP/2FA, encrypted restart, single-account identity, permission-scoped destination sync, logout and revoke. User action only on phone, never share credentials in chat.
