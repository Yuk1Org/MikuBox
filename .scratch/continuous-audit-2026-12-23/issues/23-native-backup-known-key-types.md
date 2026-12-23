# 23: Reject wrong SharedPreferences types for all known native backup keys

Type: task
Status: resolved
Blocked by: none

## What to build

Ticket 18 only validates `mihomo_profiles.profiles`, `.groups`, and `.selected`.
Other known native SharedPreferences keys are still accepted with arbitrary
backup types and then read by production code with a concrete typed getter.
For example a string `mihomo_profiles.routing:<id>` passes validation, and the
next `ProfileRouting.enabled()` call throws `ClassCastException`.

Validate every known native key against its production getter type before any
restore editor can be committed.

## Acceptance criteria

- [x] A backup with wrong SharedPreferences types for routing flags, traffic counters, core settings, routing choices, core overrides, DNS settings, or custom routes is rejected during validation.
- [x] Rejected backup import leaves existing native preferences untouched and does not run MMKV restore.
- [x] Valid backups produced by the application still validate and round-trip.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.BackupAndImportSecurityTest.backupRestoreRejectsWrongTypesForKnownNativeKeysBeforeMutation' --no-daemon --console=plain`
  → `MMKV restore must not run for mihomo_profiles/routing:profile-1 expected:<0> but was:<1>` (`/tmp/ticket-23-red.log`).
- GREEN: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.BackupAndImportSecurityTest' --no-daemon --console=plain`
  → 27 tests passed (`/tmp/ticket-23-green4.log`); `RegressionTest` passed in the same pre-change focused run (`/tmp/ticket-23-green3.log`).
- Implementation: `BackupManager.parse()` now calls `requireKnownType()` for every known native SharedPreferences key before any editor can be committed, enforcing the concrete types used by the production getters; unknown keys and legacy coercible values outside those getters remain accepted.
