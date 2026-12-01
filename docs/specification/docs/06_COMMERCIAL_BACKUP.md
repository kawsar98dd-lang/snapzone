# 06 — Commercial operation, backups and upgrades

## Customer lifecycle
Owner creates deployment ID and resource manifest, provisions dedicated D1, R2 namespace/bucket, Worker and worker credentials using protected CI. Generates one-time activation code (short expiry, hashed, redeem once). Customer enrolls the signed APK, accepts disclosure and connects own authorized account. Personal deployment is created explicitly with non-expiring owner entitlement; customer APK cannot change policy. Separate deployment ID in all auth contexts; no cross-customer lookup. Central owner console can be a protected CI workflow initially; optional Android owner flavor later. No dependence on a second Android device.

Manual payment: customer submits amount, channel, reference and optional receipt; owner verifies independently, unique payment reference prevents double credit, append audit record. Approve/reject with reason; renewal extends from max(now, existing expiry) by selected plan period. Pricing and grace period configurable; example 30 days + 3 days grace is a proposal, not fixed price. Signed entitlement contains deployment ID, plan limits, expiry, issued_at, token ID/version; edge verifies against pinned public key, worker checks via API before sends. Central private signing key separate. Short entitlement TTL (e.g. 24h maximum, never beyond actual expiry); revocation latency bounded by refresh TTL, explicit emergency stop on deployment API; fail closed after cached entitlement expires. Expired workspace read/export/disconnect remain accessible. No deletion or hostage data. Plan limits for connected accounts, enabled destinations, job/day, media bytes and support; adjustable after benchmark. Fees for software/support not resale of prohibited hosting resources. Confirm commercial use permissions and customer ownership; no signup/quota circumvention.

## Backup matrix
| Asset | Frequency / target | Restore |
|---|---|---|
| D1 | daily encrypted export + Time Travel where available | new staging D1, compare counts/schema, remap binding |
| R2 | incremental manifest + changed objects; weekly off-provider encrypted copy | restore checksum-verified objects and media refs |
| Sessions | encrypted ciphertext in D1; key kept separately | owner/customer-approved restore, recheck revoked sessions |
| Source | every release, GitHub private + source ZIP | checkout tagged release |
| Signing key | one-time + rotation procedure, offline encrypted copies | same key for APK updates |
| Configuration | every deploy, no plaintext secrets | reissue scoped credentials, bind correct deployment |

Targets RPO 24 hours, RTO 4 hours for manual restore with host available; not guaranteed. Keep daily 7 and weekly 4 snapshots subject to quota; never rely solely on R2 in same Cloudflare account. Encrypted offline export via phone; do not publish sensitive exports to GitHub Releases or CI artifacts. Use verified encryption and password/key separate; checksum manifest, schema version and deployment ID. Export via scoped CI D1 backup flow or supported REST API; ensure short-lived URLs not printed. R2 copies may be expensive if duplicated; deduplicate and enforce budget. Test restoration in separate staging with sending disabled.

## Host migration
Pause new claims and outgoing jobs, gracefully stop old worker, revoke its token, increment deployment fence, wait for outstanding sends to settle. New host with fresh scoped worker token and correct key starts in dry-run, checks DB/Telegram access, revalidates authorized sessions. Review uncertain sends; resume approved pending jobs, skip expired occurrences by policy. Never restore the same live session on two hosts simultaneously. If old host unreachable, treat in-flight sends as uncertain; cannot guarantee zero duplicates. Change worker host without APK/edge changes. Cold standby only unless capacity actually provisioned.

## Release and upgrades
Master repository with SemVer tags and protected branches; immutable checksummed worker bundles and signed APK manifest. Same signing certificate for customer updates; private release distribution through authenticated link if desired. No silent sideload; Android prompts for approval. API backward compatible at least one prior app version; additive migrations before code cutover, schema version health, no destructive rollback. Canary personal deployment -> one consenting pilot -> staged customers. Backup before schema change, release rollback only if compatible; otherwise forward fix or verified restore with data-loss warning. CI must not automatically deploy on arbitrary PR or expose secrets. Update log and support steps supplied with every release.
