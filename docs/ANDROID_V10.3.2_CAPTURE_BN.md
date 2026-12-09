# V10.3.2 — Owner Review screenshot access

- Owner-requested full foreground screenshot capture in the separate signed debuggable Review app (com.nativeautoposter.pro.review).
- All activity screen lock requests clear FLAG_SECURE in this exact package. Ordinary Compose dialogs inherit the activity policy. Settings reports capture enabled; no switch is required.
- Android OS/device restrictions still apply. Android 13+ recent-app preview suppression remains enabled, independently of manual screenshots.
- Warning: screenshots may expose private account details or authentication codes; redact before sharing.
- CI debug, staging and production screenshot rules unchanged. Encrypted local storage, API authentication, live delivery gates and backend unchanged.
- Version code 24; same Review package and existing apk-development signing environment. Install stable-signed-review-apk over V10.3.1 after certificate verification; do not uninstall.
- Development CI and manual signed Review build must pass. Physical screenshot and update installation must be checked on device.
