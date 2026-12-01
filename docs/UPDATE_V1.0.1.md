# V1.0.1 development hardening — not production-ready

## Implemented and locally tested
- Additive migration 0003: refresh replay history, template versions, media reservation idempotency and lookup index. Apply after 0001 and 0002; no destructive migration.
- Refresh-token reuse revokes the whole device family. Concurrent refresh requests can cause re-enrollment; client requests should be serialized.
- Deployment-local emergency stop: distinct 64-hex OWNER_AUTH_SECRET (not worker secret); pauses new claims, expires and fences lease, cancels pending jobs, quarantines in-flight jobs as uncertain. Cannot undo a message already sent. No automatic resume.
- Version-checked text draft edits (drafts referenced by jobs or schedules are immutable); template rename and version-checked delete (If-Match integer + Idempotency-Key).
- Optional private R2 MEDIA binding. Authenticated reservation with size/mime/SHA-256 and idempotency key, bounded direct upload, content checksum, completion head/size verification, metadata list, deletion blocked for referenced media. Conservative provisional limit 8 MiB/object and 64 MiB total; 500 reservations maximum. MIME declared and checked for consistency, not content sniffed. Upload interrupted after lock requires operator recovery. Reservation key lifetime ends on deletion. No public object URLs or file download endpoint. No post attachment or live media delivery yet; requests supplying media_ids are rejected. Storage API is tested using a fake bucket, not R2.
- Optional `--bucket` flag to offline config generator. No provider resources created.

## API changes and decisions
Media upload uses authenticated PUT to returned relative upload_path, rather than a signed external URL. No extra credentials, no browser access. POST /v1/media/init requires Idempotency-Key. POST /v1/media/{id}/complete verifies stored object size; direct upload verifies SHA-256 before writing. DELETE /v1/media/{id} rejects referenced or uploading records. Owner stop secret must be added as a protected deployment secret, never in APK. These are provisional design decisions pending approval and provider testing. The older validation report describes the original baseline; this file supersedes only the items explicitly implemented here.

## Actual validation
See edge-test-v101.txt and worker-test-v101.txt. TypeScript compilation + 9 SQLite/fake-bucket integration tests; 7 Python tests. No real D1/R2, Telegram, Android, Docker, CI or load test was run. No external account, credential or deployment action was performed.

## Outstanding release blockers
Secure authorized live Telegram account connection and session lifecycle, group sync, real delivery, media attachment and send, complete Android screens, APK build/signing, signed entitlement and payment approval, encrypted backup/restore, full recurrence and rate limits, actual D1/R2 concurrency and ARM64/AMD64 container validation, production provisioning/upgrade, full contract and security review. The original specification is retained. Do not deploy to customers or advertise a finished product. Live and commercial sending remain disabled. No guaranteed free hosting or uptime.
