# V10.2 — প্রথম staging API deployment (production নয়)
নতুন manual-only workflow `.github/workflows/staging-first-deploy.yml` ও `scripts/staging_first_deploy.py` যোগ হয়েছে। APK, API source, Python worker, পুরোনো workflows এবং migration অপরিবর্তিত। নতুন Worker ও ফাঁকা D1-এর জন্য মাত্র; কোনো existing schema বা Worker থাকলে থামবে। ব্যর্থতার পর ডাটাবেজে কিছু migration থেকে যেতে পারে; retry বা delete করার আগে review করুন।

1. Private GitHub repo-তে দুইটি নতুন ফাইল যোগ করুন, বা full source ZIP থেকে আপডেট করুন।
2. Actions → Staging API - first deployment (no live posting) → Run workflow, main, database_id দিন, operation=review. এটি cloud credentials ছাড়াই SQLite test ও Wrangler dry-run করবে।
3. Review pass হলে Cloudflare account ID ও account-scoped token (Workers Scripts Edit, D1 Edit; প্রয়োজনমতো Account Settings Read) GitHub Settings → Environments → staging → Environment secrets-এ CLOUDFLARE_ACCOUNT_ID, CLOUDFLARE_API_TOKEN নামে রাখুন। Token/chat/source-এ দেবেন না। Free plan যাচাই করুন; workers.dev subdomain আগে সক্রিয় করুন।
4. একই workflow-তে deploy_new_staging ও নিজের workers.dev subdomain label দিন। এটি বাস্তব staging deployment; অনুমোদন থাকলেই চালাবেন। D1 ফাঁকা না হলে অথবা Worker থাকলে থামবে। ১৪ migration, paused bootstrap ও public health পরীক্ষা করে। Owner/Worker runtime secrets এখনো নেই; pairing, OTP, R2, live posting, production gate অপরিবর্তিত।
5. Run summary ও health URL পাঠান (secrets নয়)। Public health একা live readiness নয়।

স্থানীয়ভাবে SQLite migrations + পুনরাবৃত্ত bootstrap, YAML syntax ও uploaded config byte match যাচাই করা হয়েছে। Wrangler dry-run, actual D1/Cloudflare API compatibility, worker list response, GitHub Actions execution এখনো পরীক্ষা হয়নি; প্রথম review run-এ যাচাই করুন।
