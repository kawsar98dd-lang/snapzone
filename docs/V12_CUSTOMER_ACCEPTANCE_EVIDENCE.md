# V12.0 customer acceptance evidence checkpoint (not production)

Current verified evidence: development CI 48901509296 passed on 272d532328606b3890301ffc0a4cd43dc8359a30; customer native run 48901509468 was still in TDLib build; previous signed acceptance run 48900302789 used 6c8c9f0 source and unprovisioned Telegram configuration. Latest parent 7e48ce00d8db111bf4bf8470357b581354567b78 includes forward request binding fix, not yet compiled. No release or public gate changes.

This batch rejects ignored old Android build outputs before private build and adds an owner-controlled private signing wrapper: exact source and unsigned SHA256 manifest, existing PKCS12 alias native-review and pinned certificate, package/version and SDK checks, zip alignment, signature v2 and signer count checks, post-sign metadata comparison, encrypted 7z header and archive test, no automatic upload. It requires a private non-CI host and existing key, password and pin; never send secrets through chat. 7z password is visible to local process inspection: exclusive owner host only. The signer is for the existing 11.2.3 customer acceptance package, not V12 production. Local bash syntax and 11 fail-closed preflight cases were checked against the signer source, not an actual signature or Telegram test. No real APK, credentials, Android tools or key available locally for end-to-end signing.

## Customer release gates (all required, record exact source, signed certificate and non-secret evidence)
1. Product application registration on my.telegram.org, owner-controlled private build and pinned signing. No per-customer API prompts, no public artifacts with credentials.
2. Install over existing customer APK without data reset, activate and renew with a valid test license; verify expiration/revocation.
3. Real Telegram OTP and 2FA on the owner's device, identity isolation, disconnect/reconnect; no OTP screenshots or secrets in evidence.
4. Verify owned-channel one-message private acceptance, actual Telegram receipt, reject unowned or wrong pinned chat and uncertain resend.
5. Verify text/photo/video (direct file upload), forward attribution and protected-content denial; release gates remain locked until implementation and acceptance.
6. Verify Once Telegram schedule, timezone, edit/cancel/readback, duplicate draft, collision protection.
7. Group posting only explicitly authorized by group rules with fresh membership and content-specific rights; no unrestricted repetitive promotion.
8. Daily/Weekly background session and execution: not implemented. Reminder is not delivery. Requires reviewed opt-in, encrypted content, lease revalidation, occurrence journal and explicit stopping behavior. Android may defer work.
9. Verify restart, force-stop, network loss, expired lease and lost permission; no hidden send or retry.
10. BN/EN, dark/light, accessibility, navigation, device memory and battery measurements.
11. Emulator 4/16KB actual instrumentation, dependency audit and lint; independent security review, disaster recovery and existing data integrity.
12. Signed production APK exact-source evidence; production package/signing decision separate from development acceptance; no main merge until all relevant gates pass.

No new services, credentials, Cloudflare config, databases, keys or release gate modifications. No new CI triggered while current run is active. A product API pair and a reviewed private build/signing host are prerequisites; the Android-only owner cannot run these host scripts in the current chat. Do not claim full customer readiness.
