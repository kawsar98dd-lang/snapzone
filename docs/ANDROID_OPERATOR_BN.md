# সর্বশেষ: 2.1.0-pilot-rc

কেবল controlled private channel Bot API pilot-এর জন্য নতুন [LIVE_PILOT_RC_BN.md](LIVE_PILOT_RC_BN.md) দেখুন। নিচের নির্দেশনা পুরোনো development baseline-এর historical notes। ব্যক্তিগত লগইন ও production release এখনও বন্ধ।

# Android-only developer guide

এই সংস্করণ শুধু development baseline। এখন Cloudflare, Telegram API ID/hash, Oracle বা payment setup করার দরকার নেই। কোনো বাস্তব OTP/2FA দেবেন না।

1. ZIP extract করে private GitHub repository-তে root-এর ফাইলগুলো upload করুন; `.github` ফোল্ডার বাদ দেবেন না।
2. Actions > Development CI > Run workflow। GitHub plan/budget আগে দেখুন। CI সফল হয়েছে এমন দাবি করা হয়নি; workflow-ও প্রথমবার GitHub-এ যাচাই করতে হবে।
3. Android job সফল হলে development-debug-apk artifact পাওয়া যেতে পারে। এটি production APK নয়; debug signing, development testing only। অ্যাপ শুধু একটি HTTPS test API-র জন্য enrollment এবং সীমিত screens দেয়।
4. Tests পাস হলেও বাস্তব Telegram account login, live posting, R2 media, full commercial licensing, signed release, backup/restore ও D1 validation বাকি। বর্তমান কোড production deploy করবেন না।
5. Offline provision review কেবল configuration template বানায়, কোনো Cloudflare resource তৈরি করে না।

পূর্ণ source completion ও live acceptance শেষ হওয়ার পরে মূল `docs/specification/docs/07_DEPLOYMENT_ANDROID.md` নির্দেশনা ব্যবহার করুন।

### V1.4.0 হালনাগাদ
পেমেন্ট রেকর্ড ও লাইসেন্স মেয়াদ দেখার ডেভেলপমেন্ট UI যোগ হয়েছে। বাস্তবে টাকা পাঠাবেন না। এনক্রিপ্টেড অফলাইন backup/restore এবং owner license ledger পরীক্ষিত; স্বয়ংক্রিয় D1/R2 backup, Android-only owner administration, লাইভ Telegram ও production delivery সম্পন্ন নয়। Phase 04 রিপোর্ট দেখুন। GitHub Actions-এর Offline provision review এখন RAM target-সহ দুইটি non-secret review file দেয়; কোনো resource তৈরি করে না।

### V1.5.0 হালনাগাদ
এটি এখনো ডেভেলপমেন্ট সোর্স। `Development CI` চালালে লোকাল HTTPS Worker/API integration test-ও চলবে; এর জন্য CI-তে Python 3.11 যোগ হয়েছে। CI এখানে চালানো হয়নি। Offline provision review এখন `bootstrap.sql` দেয়, যা মাইগ্রেশন 0001–0008-এর পরে একটি paused personal deployment তৈরি করে; একই slug আবার চালালে আগের তথ্য পরিবর্তন করে না। অন্য slug একই DB-তে ব্যবহার করা যাবে না। কোনো বাস্তব Cloudflare resource তৈরি করবেন না, কোনো Telegram OTP/2FA দেবেন না, APK সফলভাবে build/QA না হওয়া পর্যন্ত বাস্তব ব্যবহার বা বিক্রি করবেন না। Release blockers: `PHASE_05_INTEGRATION_ACCEPTANCE_V1.5.md`।
