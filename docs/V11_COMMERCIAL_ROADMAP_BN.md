# V11–V12 Commercial roadmap (approved target 2026-12-10)
| Version | Work | Mandatory acceptance |
|---|---|---|
| V11.0 | Existing native foundation | exact-commit CI, ABI, 4/16KB, secure storage, dependency review, signed upgrade fixture/device acceptance |
| V11.1 | Local account registry, isolated vault, TDLib lifecycle, real login and channel management | slot reservation, duplicate identity, restart/logout/revoke, secure non-debug pilot; 30-slot storage design only |
| V11.2 | Authorized text/media | permission/identity checks, delivery receipts, uncertainty, no spam |
| V11.3 | Once/Daily/Weekly | server-side acknowledgement, bounded rolling schedule, retry/cancel/reconciliation |
| V11.4 | Resource optimization | 5/10/15/20/30 load test, battery, RAM, background, process death |
| V11.5 | Shared commercial Workers/D1 license plane | tenant schema + auth, activation redemption, signed lease, device proof, replay/revocation/downgrade and cross-tenant tests |
| V11.6 | One-owner Admin Panel | MFA, customer CRUD, package/feature policy, manual payment approval, audit and revocation |
| V11.7 | Universal APK enrollment/configuration | trusted endpoint, own registered Telegram app API configuration (no per-customer API entry), key rollover, migration/export and safe tenant reset |
| V11.8 | Premium BN/EN UI | accessibility, dark/light, Android-only workflows, screenshots excluding secret entry |
| V11.9 | Commercial final audit | 100 synthetic tenants, 30 local account tests, security, backup/restore, quota and device verification |
| V12.0 | Final release | exact-commit full gates, owner-approved deploy, old signer compatibility, rollback guide |
Parallel work allowed only on isolated non-live foundations, never bypass V11.0 acceptance to enable real login. Commercial schema/policy groundwork may precede V11.5; no endpoint enabled prematurely.
