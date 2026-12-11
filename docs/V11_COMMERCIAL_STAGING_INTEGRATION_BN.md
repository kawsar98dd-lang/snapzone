# V11 Commercial staging integration — offline acceptance
Base f1135da5939424c3bace361572db699a7b55cb01. No production mutations.

## Evidence
Node 22.16.0: 44/44 commercial tests pass, including a new cross-Worker integration test. The test uses the generated disabled deployment plan, all four migrations in a disposable SQLite database, actual admin/customer HTTP handlers, synthetic Access identity and fresh ephemeral cryptographic keys. Checks disabled endpoint denial, missing Access context denial, grant creation, activation and replay rejection, read-only recovery, signed lease verification, package downgrade, device revocation, SQLite integrity and foreign keys. No Cloudflare runtime, Telegram request, Android build, signing or secrets accessed.

## Owner-only staging checklist (Android browser)
1. Complete the existing Native Foundation CI #17; inspect compile, lint, ABI, both emulator tests and dependency audit. Base CI is not proof of later commits. Do not restart while running. Development CI #90 passed only on base c71e35c0.
2. Open https://dash.cloudflare.com/ in a trusted browser. Select the intended account. Verify the available domain, isolated test D1 and direct Access-protected admin hostname; use a different customer hostname. Never point test configuration at the legacy database. Do not create or deploy anything until separately authorized.
3. Verify the admin Worker is protected by Worker Access with owner-only identity and MFA, no bypass, no static asset router or service-binding proxy. Review the audience, owner identity, and exact direct hostname. Official reference: https://developers.cloudflare.com/workers/configuration/cloudflare-access/.
4. Generate the disabled plan using the prior preparation guide. Keep generated configs outside Git. Owner configures secrets through protected interfaces only; no credentials in chat, logs, source or public repository. Verify the lease public key matches the actual signer. Review the D1 ID and rate-limit binding.
5. Separately authorize isolated staging deployment. With endpoints still disabled, verify actual D1 migrations, backup, runtime bindings and denial of unauthenticated/disabled requests. Only then authorize an isolated test customer's activation, recovery, renewal, package downgrade and revoke. Never enable real Telegram dispatch as part of this server test.
6. After exact-head Development and Native CI succeed, review signing and device acceptance separately. Real OTP/2FA must occur on the owner's device, using registered app configuration; authorized owned-channel testing only. Maintain independent login, text and media release locks until their respective acceptance criteria pass.

## Gate status
Native CI #17 running at the check in this turn. New integration test is local only. No additional CI started. No production merge, database migration, configuration changes to live resources, signing key changes or live account activity. Remaining: real Cloudflare resource/Access/D1 checks, exact-head CI, signed physical-device acceptance, production approval.
