# Commercial control plane foundation — not deployed
ADR: ../../docs/V11_COMMERCIAL_ARCHITECTURE_BN.md.
0001_control_plane.sql is a separate new database schema. Do not apply it to an existing customer/legacy database. No wrangler binding, HTTP endpoint, signing key, production license, payment flow or activation UI is implemented. The schema stores only tenant/entitlement/device public-key fingerprint and keyed code digest metadata. No Telegram credentials or message data. License feature mask v1: bit 0 text, bit 1 media, bit 2 once, bit 3 daily, bit 4 weekly; unknown bits rejected. Packages 5/10/15/20/30, one current license per tenant, one active device (proposed policy). Schema constraints are defense in depth, NOT a substitute for server-side authorization, proof of device key possession, expiry/revocation checking or atomic activation. Audit rows are structured but no append-only guarantee until authenticated service layer exists.
Local validation: python -m unittest discover -s tests -p test_commercial_control_plane.py -v. D1 runtime compatibility and concurrent requests remain unverified. Existing legacy control plane is unchanged. Future API must derive tenant from verified credentials, use tenant-scoped parameterized SQL and use atomic conditional writes. Separate physical database for the new commercial service, shared by commercial tenants.

## 0002 internal lease issuer (development)
Apply 0002 after 0001 only on the separate commercial database. Internal Workers-compatible JS core accepts an already-enrolled device proof, verifies P-256 SPKI fingerprint and raw signature, then performs a single conditional insert with RETURNING and unique nonce receipt. Server-side nonextractable signing key required; no key included. Uses NAP1 contract. Client proof timestamp must be within ±60 seconds of server time; signed request domain NAP1-DEVICE-RENEW and exact fields defined in source. Android proof generation and trusted challenge transport not integrated. No public HTTP route, activation code redemption, admin endpoint, rate limiter, key provisioning, or D1 binding. Receipt table is append-only; retention/quota strategy must be designed before deployment. Local tests use actual SQLite via Node 22 and generated WebCrypto keys, not live Cloudflare D1. Run node --test license-api/commercial/test/*.test.mjs. D1 RETURNING usage follows https://developers.cloudflare.com/d1/best-practices/query-d1/; real runtime verification pending.

## 0003 activation foundation
Internal activation grant and redemption core, migration 0003, seven local SQLite/WebCrypto tests. See ../../docs/V11_COMMERCIAL_ACTIVATION_BN.md. No public routes or admin credentials; do not deploy without remaining gates.

## 0004 trusted admin core
Atomic command/audit receipts, customer and package management, renewal, suspend/resume, revoke and bounded listing. Internal only; no authenticated HTTP gateway yet. See ../../docs/V11_COMMERCIAL_ADMIN_CORE_BN.md.

## Admin gateway (development only)
Direct Access-authenticated Worker entry src/admin-worker.mjs, explicit enable/origin/audience/owner settings and runtime secret, no deployment configuration yet. Six local gateway tests. See ../../docs/V11_COMMERCIAL_ADMIN_GATEWAY_BN.md. Do not deploy before real Access/MFA and D1 verification.

## Owner dashboard batch
Worker-served BN/EN dashboard and summary; existing authenticated gateway serves all assets. See ../../docs/V11_ADMIN_DASHBOARD_BATCH_BN.md. Real browser, Cloudflare Access, D1 and deployment validation required.

## Customer HTTP gateway
Separate direct customer Worker (src/customer-worker.mjs), activation/renewal routes; mandatory rate limiter and runtime-only secrets. Disabled example Wrangler configuration; not deployed. See ../../contracts/commercial-customer-http-v1.md and ../../docs/V11_CUSTOMER_GATEWAY_BATCH_BN.md. Android integration and actual Cloudflare validation pending.

## Android enrollment core
See ../../docs/V11_ANDROID_ENROLLMENT_CORE_BN.md. Device proof, encrypted binding and HTTPS adapter are internal development code only; no customer UI, runtime configuration or live enablement.

## Android candidate lifecycle
Isolated customerCandidate variant with activation and foreground-only lease renewal UI; no provisioned origin or public trust key, no Telegram access. See ../../docs/V11_CUSTOMER_LICENSE_LIFECYCLE_BN.md.

## Commercial slot and recovery batch
Read-only device binding recovery, signed-lease empty slot allocation and disabled admin deployment example. See ../../docs/V11_COMMERCIAL_SLOT_RECOVERY_BN.md. No actual native customer login or live deployment.

## Licensed native login adapter
Separate locked commercial native login source; no registered app credentials, real endpoint or enablement. See ../../docs/V11_LICENSED_NATIVE_LOGIN_BN.md. Native build and real lifecycle validation required; customer posting remains disabled.

## Consolidated deployment readiness
Owner command receipt readback, dashboard uncertainty lock, public metadata preflight and 100-tenant sequential synthetic capacity test. See ../../docs/V11_DEPLOYMENT_READINESS_BN.md. No live resources or production secrets provisioned.
