# Commercial license wire contract — NAP1 (development, not deployed)
This is a **new** commercial lease, not the legacy deployment entitlement. A real key issuer, activation API, device proof, and protected enrollment remain required. No production trust root or signing secret is provided. Only approved destinations and provider limits; never license abuse.
## Envelope
NAP1.kid.payload.signature, where payload and signature are canonical unpadded base64url. Signature = P-256 ECDSA SHA-256 over decoded payload bytes, raw 64-byte r||s (WebCrypto format). Android verifier converts strict scalars to JCA DER. Key ID from pinned trusted SPKI keyring; no server-supplied key trust. Payload ASCII, 15 LF-separated fields, no trailing LF:
1. NAP1
2. native-autoposter-license (issuer)
3. native-autoposter-android (audience)
4. key ID
5. customer UUID canonical lowercase
6. license UUID
7. device UUID
8. SHA-256 hex fingerprint of enrolled device SPKI
9. random request challenge (32-byte canonical unpadded base64url)
10. strictly positive lease revision (safe integer; monotonically increment on **each** issuance, separate from existing entitlement revision)
11. package limit 5,10,15,20,30
12. feature mask 0..31 (text=1,media=2,once=4,daily=8,weekly=16)
13. enabled 0 or 1
14. issued Unix seconds
15. expiry Unix seconds, no more than 86400 seconds after issuance and never later than subscription expiry (issuer responsibility).
All numbers canonical unsigned decimal, JS safe integer. No extra fields or unknown format allowed.
## Time and replay
Fresh random challenge per online request, one response accepted, authenticated device proof before signing. Verify RTT <=30 seconds using Android elapsedRealtime; estimate time conservatively from signed issuance plus rounded-up whole RTT, then add monotonic elapsed time. Lease in RAM only. After process restart require online renewal, never trust wall clock or cached lease. Persist registry revision; fresh issuance revision must increase; no rollback-proof device storage claim. Network errors deny new operations when no current lease; revocation latency bounded by lease expiry, not instantaneous. Already accepted Telegram schedules may still execute.
## Remaining
Server schema needs issuance sequence and atomic challenge/device proof before integration. Private signing key belongs only to server. Production key provisioning, rotation, network transport, nonce single-use owner, trusted time orchestration, registry singleton and D1 transaction tests are not implemented here. No real activation or login enabled.
