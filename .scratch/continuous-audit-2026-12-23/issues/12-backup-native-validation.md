# 12: Validate native profile and group payloads before backup restore

Type: task
Status: resolved
Blocked by: none

## What to build

The native backup store accepts arbitrary strings for `mihomo_profiles.profiles`
and `mihomo_profiles.groups`. `validate()` therefore lets corrupt JSON through,
and restore commits it before `MihomoProfileStore`/`ProfileGroups` read it. The
result is either a silently emptied profile list or persistent group parsing
failures while backup import reports success.

Validate these JSON payloads during backup preflight, before MMKV or native
preferences are mutated.

## Acceptance criteria

- [x] A backup containing malformed `mihomo_profiles.profiles` JSON is rejected
  before MMKV restore, and the existing profile remains intact.
- [x] A backup containing malformed `mihomo_profiles.groups` JSON is rejected
  before MMKV restore, and existing groups remain intact.
- [x] A valid native profile backup still imports and restores the profile.
- [x] Existing core backup type/rollback tests remain green.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.BackupAndImportSecurityTest.backupRestore*' --no-daemon --console=plain`
  → malformed profiles/groups assertions failed because validation allowed
  `restoreAllFromDirectory` to run (`/tmp/tickets-12-red-green.log`).
- GREEN: `BackupAndImportSecurityTest.backupRestore*` → 7 tests passed; related `BackupAndImportSecurityTest` + `RegressionTest` → passed (`/tmp/tickets-10-12-related-green.log`).
- Implementation: core `BackupManager.parse()` pre-validates `mihomo_profiles.profiles` and `.groups` via canonical JSON validators before any editor is committed; native valid backup restore remains covered through `MikuRayProfiles`.
