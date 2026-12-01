# V10.1 — Android CI SDK Fix

## রিপোর্ট করা সমস্যা
V10.0 Development CI-এর Edge ও Python job সফল, Android job `sdkmanager: command not found`, exit 127-এ বন্ধ হয়েছে। ফলে Gradle build, lint, unit test এবং APK upload চলেনি।

## সংশোধন
- `.github/workflows/ci.yml`, `apk-signing.yml`, `release-acceptance.yml` — Java setup-এর পর `android-actions/setup-android@v4` দিয়ে SDK command-line tools, platform-tools, API 35 এবং Build Tools 35.0.0 প্রস্তুত করা। Action-এ SDK license acceptance সেট আছে।
- `scripts/verify_android_sdk.sh` — SDK root, sdkmanager, android.jar, aapt, apksigner, zipalign পরীক্ষা; GitHub env-তে SDK path রাখে।
- `android/app/build.gradle.kts` — Build Tools 35.0.0 স্পষ্ট করা। Gradle 8.10.2, AGP 8.8.2, JDK 17 ও package IDs অপরিবর্তিত; versionCode 20।
- সাতটি SDK preflight/ordering regression test। Migration 0001–0014 ও posting scope পরিবর্তন করা হয়নি।

## ফোন থেকে
1. ZIP extract করুন। `Native_AutoPoster_PRO_source` ফোল্ডারের ভেতরের সব contents বিদ্যমান repo root-এ replace/update করুন। `.github` ও `scripts` যেন বাদ না যায়। কোনও credentials commit করবেন না।
2. নতুন commit-এর Development CI run খুলুন; পুরনো failed run re-run করলে পুরনো commit ব্যবহার হবে। নতুন workflow dispatch-ও করা যায়।
3. Android job-এ Setup Android SDK (API 35) ও Verify Android SDK installation ধাপ সফল হওয়ার পর Gradle compile/lint/test চলবে। পরবর্তী ধাপে নতুন error এলে সেই log অনুসরণ করতে হবে।
4. সবুজ Android job হলে run Summary > Artifacts > development-debug-apk download করে extract করুন। APK-এর package ID `com.nativeautoposter.pro.dev`। এটি production APK নয়; debug signing key পরিবর্তিত হলে আগের dev APK uninstall করতে হতে পারে (local test data মুছে যাবে)।
5. `docs/ANDROID_REVIEW_V10_BN.md`-এর device checklist অনুসরণ করুন। Production signing gate বন্ধ আছে; bypass করবেন না।

## প্রকৃত লোকাল পরীক্ষা
67 TypeScript/SQLite + 131 Python + 15 pure Kotlin smoke = 213 successful cases. YAML/shell syntax ও XML parsing successful. Preflight tests fixture SDK files দিয়ে চালানো হয়েছে, প্রকৃত Android SDK নয়। Raw logs: `edge-test-v1010.txt`, `python-test-v1010.txt`, `kotlin-test-v1010.txt`, `workflow-check-v1010.txt`।

## সীমাবদ্ধতা
এখানে Android SDK ও Gradle নেই; GitHub Actions নতুন commit চালানো হয়নি এবং প্রকৃত APK তৈরি হয়নি। ফলে SDK fix পরবর্তী Android compilation, lint, APK signature ও device behavior নিশ্চিত নয়। পূর্ণ live multi-account, general authorized group sync, production personal login UI, commercial delivery, production recovery ও অন্যান্য 12টি acceptance gate অপরিবর্তিত। এই প্যাকেজ CI correction; feature-complete production release নয়। প্রকৃত Telegram/Cloudflare deployment হয়নি।
