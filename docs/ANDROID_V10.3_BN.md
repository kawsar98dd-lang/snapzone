# V10.3 Android navigation and diagnostics (development only)

- Compact fixed header, bottom navigation, separate settings and grouped personal features.
- Subscription and payment navigation hidden; routes, existing data and backend unchanged.
- Guided demo flow on Home, post steps and collapsible experimental personal login.
- System page shows server-reported mode and last heartbeat, not a claim of live delivery.
- Debug screenshot review now includes only non-sensitive More and Settings pages. Account, group, post, profile and all other previously protected sensitive pages remain protected. Release and staging remain secure.
- Android versionCode 22; backend stays V10.2 and API contract unchanged. No migration, deployment or credential change.
- Current audit verified a fresh lease and advancing heartbeat but no mock receipt. Create one demo-only job from Android and rerun the existing read-only audit. A mock receipt is not real delivery.
- No live login or posting enabled. Personal account transport and hosting permission still need independent validation. Production release gate remains blocked.
- Development CI must pass, then install the debug APK and verify on a physical device. Existing debug signature must match to update without data loss; do not uninstall or clear app data merely to bypass a signing mismatch.
