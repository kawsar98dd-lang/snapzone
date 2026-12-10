# V10.4 — Owner authentication readiness (development)
- Android versionCode 25, unchanged Review package and existing permanent signing key.
- Direct owner TLS authorization input validation and allowlisted errors. Certificate trust, pinning, no redirects, no automatic OTP retries, and separate direct endpoint remain required. Timeout now covers the existing bounded verification steps. No new credential relay or logging.
- Expired owner invitation cannot issue a new challenge, move to password, or save a session after identity verification. Existing encrypted vault/key format and no-overwrite semantics unchanged.
- Dashboard adds jobs_display (legacy jobs unchanged); simulated receipts are displayed separately from failed jobs. No state migration or database data mutation. Until staging API is deliberately updated, the client labels legacy counts honestly.
- Wispbyte personal user-account automation is not approved for this deployment. Do not start the personal authorization service there, upload a Telegram session, or activate delivery flags. Keep live functionality off. A separately authorized private host, trusted direct HTTPS, provider permission and device security review are prerequisites. No paid plan purchased.
- Existing Review APK permits screenshots, including sensitive pages: do not enter real credentials in this development build until sensitive-input security has been reviewed.
- Mock receipt was observed in the Android system view. Independent audit still required.
- CI, signed APK update and real owner OTP/2FA/reconnect acceptance are not yet established by this commit. Production release gate remains blocked.
