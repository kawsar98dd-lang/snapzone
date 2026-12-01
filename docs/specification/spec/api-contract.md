# API contract baseline (developer must generate OpenAPI 3.1 and contract tests)

All customer routes deployment-local. JSON UTC ISO dates, UUID IDs, decimal strings for Telegram peer IDs, cursor pagination. Auth: C=customer, W=worker scoped credential + active lease where applicable, O=owner privileged, P=public minimal. POST mutations use Idempotency-Key except login/heartbeat where specific replay controls apply. 202 for async committed job; 201 create; 409 conflict; 401/403 auth; 429 quota; 503 dependency unavailable. Error code enum includes AUTH_EXPIRED, PERMISSION_DENIED, QUOTA_EXCEEDED, WORKER_OFFLINE, TELEGRAM_AUTH_REQUIRED, FLOOD_WAIT, MEDIA_DISABLED, JOB_UNCERTAIN, LICENSE_EXPIRED, CONFLICT. All routes prefix `/v1`.

| Method / path | Role | Request / response |
|---|---|---|
| GET /health | P | version, status (no internals) |
| POST /enroll | P | one-time pairing proof -> device auth |
| POST /auth/refresh | C refresh | rotate tokens |
| POST /auth/logout | C | revoke refresh family |
| GET /dashboard | C | aggregates + as_of + next_due |
| GET /accounts | C | masked account summary |
| POST /accounts/connect | C | consent + init -> ephemeral auth flow ID/status; no OTP persistence |
| GET /accounts/connect/{flow} | C | challenge type/status/expiry; device scoped |
| POST /accounts/connect/{flow}/challenge | C | opaque encrypted response to approved worker auth channel only; no plaintext durable storage; feature gated until validated |
| DELETE /accounts/{id} | C | revoke session/cancel pending jobs |
| POST /accounts/{id}/sync | C | 202 sync job |
| GET /groups?account_id=... | C | cursor, peer metadata & permission |
| PATCH /groups/{id} | C | opt-in/out destination |
| POST /media/init | C | size, mime, hash -> reservation + signed upload target |
| POST /media/{id}/complete | C | verify object, mark ready |
| DELETE /media/{id} | C | refuse active references |
| GET/POST /templates | C | list/create |
| PATCH/DELETE /templates/{id} | C | version check |
| GET/POST /posts | C | list/create draft with media refs |
| PATCH /posts/{id} | C | update draft, version check |
| POST /posts/{id}/send | C | account + approved group IDs -> delivery job IDs |
| GET/POST /schedules | C | list/create recurrence, timezone, targets |
| PATCH /schedules/{id} | C | new version, pause/resume/cancel |
| GET /jobs | C | status, paginated history |
| POST /jobs/{id}/retry | C | safe only, uncertain requires review |
| GET /analytics | C | bounded aggregates |
| GET /subscription | C | entitlement, limits, expiry |
| POST /payments | C | amount/channel/reference, optional receipt ID |
| GET /notifications | C | cursor |
| POST /export | C | async customer data export, no decrypted session |
| GET /system/health | C | heartbeat, queue lag, resource warnings |
| GET /version | C | signed release manifest |
| POST /internal/lease/acquire | W | worker instance ID -> lease generation/expiry |
| POST /internal/heartbeat | W | lease, metrics -> renewal, stop flags |
| POST /internal/jobs/claim | W | bounded limit -> authorized job summaries + leases |
| POST /internal/jobs/{id}/start | W | revalidate authorization and mark sending |
| POST /internal/jobs/{id}/result | W | attempt ID, fence, status, safe Telegram message ID/error |
| GET /internal/accounts/{id}/vault | W | ciphertext only scoped to active job/flow |
| PUT /internal/accounts/{id}/vault | W | approved authorization result ciphertext only |
| POST /internal/groups/sync | W | validated bounded delta for authorized account |
| POST /owner/deployments | O | provision manifest, audit |
| POST /owner/payments/{id}/approve | O | independently verified payment, idempotent |
| POST /owner/entitlements | O | issue/renew/revoke signed deployment-bound license |
| POST /owner/emergency-stop | O | pause deployment, revoke worker lease |

Central owner endpoints belong to separate license API; deployment API has a scoped emergency-stop mechanism and receives signed entitlement. Never route central calls to private session or media. Formalize request schemas, max sizes, endpoint ownership and test fixtures before implementation.
