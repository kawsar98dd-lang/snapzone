# V10.3.1 — স্থায়ী Review APK signing (development only)

## কারণ
CI debug APK-এর package com.nativeautoposter.pro.dev একই হলেও প্রতি নতুন GitHub runner-এ আলাদা debug key তৈরি হতে পারে। পুরোনো APK থেকে private signing key উদ্ধার করা যায় না।

## নিরাপদ migration
- নতুন Review package: com.nativeautoposter.pro.review। পুরোনো .dev অ্যাপ পাশে থাকবে; uninstall বা clear data দরকার নেই।
- নতুন Review-তে একই HTTPS API ও একটি নতুন একবার ব্যবহারযোগ্য enrollment code লাগবে। আগের server D1 তথ্য বদলাবে না।
- পুরোনো .dev অ্যাপের নিরাপদ local session স্থানান্তর করা হবে না। নতুন Review কাজ করলে মালিক পুরোনো .dev অ্যাপ থেকে logout করতে পারেন।
- স্থায়ী Review key দিয়ে ভবিষ্যতে একই .review package এবং ক্রমবর্ধমান versionCode ব্যবহার করুন। Debug, staging, production signing আলাদা।

## Android থেকে একবার GitHub setup
Settings > Environments > New environment: apk-development.
Deployment branches: main only, if available.
Environment secrets: DEV_APK_KEYSTORE_B64, DEV_APK_STORE_PASSWORD.
Environment variable: DEV_APK_CERT_SHA256 (64 lowercase hex).
Key alias: native-review. PKCS12 keystore with same key/store password.
Keep the private key and password backed up offline, not in Git, Actions artifacts, logs or messages.
Run Actions > Stable owner Review APK (development only) > Run workflow, main.
Only install artifact stable-signed-review-apk. CI debug metadata is not an installable APK.

## যাচাই
Review workflow checks actual certificate against configured fingerprint, package, SDK, versionCode, signature scheme and checksum.
Production and staging workflows and release gate unchanged. Review is debuggable, development-only; no real Telegram delivery approval.
Mock receipt, physical UI checks and hosting/live acceptance remain pending.
