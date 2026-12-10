# V10.5 — সহজ Owner Login (development only)

- আগের তিনটি ঘরের পরিবর্তে একবারের Setup Code ও নিজের ফোন নম্বর। Setup Code-এর ভেতরে পূর্বনির্ধারিত HTTPS origin, SHA-256 leaf certificate fingerprint এবং একবারের invitation রয়েছে।
- কোনো TLS check, server-side owner binding, expiry, session encryption বা live posting gate সরানো হয়নি। Setup code কোনো নতুন login authority নয়; আগের one-use invitation বহন করে।
- Setup Code কোনো লগ, database, saved UI state বা GitHub-এ রাখা হয় না। Android form memory-only; clipboard ব্যবহার করলে পরে মুছে ফেলুন। শুধু login dialog-এ SecureFlagPolicy.SecureOn; সাধারণ Review screen capture অপরিবর্তিত।
- অনুমোদিত ও নিজের নিয়ন্ত্রিত host-এর বিদ্যমান OWNER_PERSONAL_AUTH, OWNER_TLS_CERT এবং OWNER_INVITATION environment থেকে helper ব্যবহার করা যায়:
  python scripts/owner_setup_code.py --origin https://YOUR-APPROVED-HOST:8443 --output /PRIVATE-DIRECTORY/setup.txt
- এটি TLS certificate তৈরি/renew করে না, hosting চালু করে না, invitation তৈরি বা Telegram login করে না। আগে direct trusted TLS, independently verified endpoint, private directory, approved hosting ও existing owner authentication configuration প্রয়োজন। Private file 0600, no overwrite; secure transfer করে ব্যবহারের পরে মুছুন। আমন্ত্রণ server process-এর 5-minute lifetime ও one-use নিয়মে সীমিত।
- বর্তমান Wispbyte mock worker, Cloudflare, D1, server data ও signing environment অপরিবর্তিত। Real Telegram credentials ব্যবহার করার আগে host permission এবং secure dialog-এর physical device test আবশ্যক।
- একই Review package ও signing key, versionCode 26। CI, signed APK, device test, live owner OTP/2FA এবং reconnect acceptance এখনো যাচাই বাকি।
