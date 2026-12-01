# V9.0 — APK preparation (development only)

এই সংস্করণে release-like staging APK ও ভবিষ্যৎ production signing-এর সোর্স যোগ করা হয়েছে। এটি production release নয়। আগের একক account/নিজস্ব channel scope, মাইগ্রেশন ও release gate অক্ষত। Multi-account, পূর্ণ group sync, commercial delivery, Android production authorization এবং provider acceptance এখনও অসম্পূর্ণ। Personal authorization form এখনও debug-only; staging/release-এ অনুপস্থিত।

## APK variants
- Debug: com.nativeautoposter.pro, development CI artifact, debug certificate; experimental owner authorization UI আছে, বাস্তব OTP ব্যবহার করবেন না যতক্ষণ নিরাপদ device/transport acceptance না হয়।
- Staging: com.nativeautoposter.pro.staging, non-debuggable, পৃথক app data, staging key। এটি development-only signed APK candidate, personal login পরীক্ষা করতে পারবে না।
- Production: com.nativeautoposter.pro, non-debuggable, নিজের স্থায়ী production key; A01–A12 release gate বন্ধ থাকা অবস্থায় signing job চলবে না। APK sign করা মানেই production ready নয়।
- VersionCode 18, min SDK 26, target SDK 35, Java 17, Gradle 8.10.2. Play Store submission requirements আলাদা এবং প্রকাশের সময় যাচাই করতে হবে। R8/minification এই পরিবর্তনে চালু হয়নি।

## Android থেকে GitHub Actions
1. Private GitHub repository-তে পুরো source tree (hidden .github সহ) রাখুন। Development CI চালিয়ে Android job এবং development-debug-apk artifact যাচাই করুন।
2. Release acceptance workflow চালান। Android unsigned build/lint, container jobs এবং fail-closed gate আলাদা। গেট ব্যর্থ হওয়া এই সংস্করণে প্রত্যাশিত।
3. নিজস্ব trusted keytool/Android-compatible local tooling দিয়ে পৃথক staging signing key তৈরি করুন। Production key পরে পৃথকভাবে তৈরি ও offline encrypted backup করুন। একই key ভবিষ্যৎ upgrade-এ ব্যবহার করুন। কোনো private key/password চ্যাট, repository, artifact বা log-এ দেবেন না। এই ZIP-এ কোনো key নেই।
4. Private repo Settings > Environments > apk-staging. Environment-এ শুধু staging signing secrets রাখুন: APK_SIGNING_KEYSTORE_B64 (keystore file-এর base64), APK_SIGNING_STORE_PASSWORD, APK_SIGNING_KEY_PASSWORD, APK_SIGNING_KEY_ALIAS। Environment variable APK_SIGNING_CERT_SHA256-এ নিজে যাচাই করা public certificate SHA-256 fingerprint দিন। Base64 encryption নয়। Repository-wide secret ব্যবহার করবেন না। Default branch ও workflow পরিবর্তন সীমিত রাখুন; environment protection/approval আপনার plan-এ থাকলে চালু করুন। Runner/source/action-এর ওপর আস্থা না থাকলে cloud signing করবেন না; trusted offline signing ব্যবহার করুন।
5. Actions > APK signing (staging or gated production) > Run workflow > staging (default branch)। Android build, lint, zipalign, signing, apksigner verify ও package/certificate metadata check সফল হলে signed-staging-apk artifact পাবেন। ZIP খুলে APK ও verification.json নিন। Artifact সাত দিন থাকে।
6. Staging APK নিজের ফোনে install করে pairing, navigation, বাংলা/ইংরেজি, rotation, disconnect, session expiry, restart, offline/poor network এবং app update যাচাই করুন। Staging package আলাদা হওয়ায় পুরনো debug APK replace করবে না। Production package-এর debug signature আলাদা; ভবিষ্যৎ release install-এর আগে debug app uninstall/data backup লাগতে পারে।
7. Production key এখন configure করার প্রয়োজন নেই। সব source/acceptance gate independently reviewed হলে apk-production environment-এ আলাদা key ও certificate configure করার পথ প্রস্তুত। বর্তমান production mode ইচ্ছাকৃতভাবে gate-এ fail করবে; তা পাশ কাটাবেন না।

## Validation
Local: 65 Node/SQLite API tests + 124 Python tests (8 new metadata fixture tests) passed. Metadata fixture tests real signed APK validation নয়। YAML parsed and workflow shell blocks syntax-checked. Actual Android SDK, Gradle, Docker, GitHub Actions, signing, physical device, cloud, Telethon not executed. No production key generated or used. No migration added. Existing production blockers remain. See raw logs and release-gate-v900.json.

Official references:
- https://developer.android.com/studio/publish/app-signing
- https://developer.android.com/tools/apksigner
- https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts
