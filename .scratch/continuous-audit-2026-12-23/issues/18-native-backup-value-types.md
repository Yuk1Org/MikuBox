# 18: Reject non-string native backup values

Type: task
Status: resolved
Blocked by: none

## What to build

Native backup preflight validates `mihomo_profiles.profiles` and `.groups` only
when their JSON entry type is `s`. A crafted backup can instead encode those keys
as an integer or another SharedPreferences type; restore then writes the wrong
type and the next profile/group read throws `ClassCastException`.

Require the native profile/group/selected keys to be string values during backup parse,
before any editor is committed.

## Acceptance criteria

- [x] A backup with a non-string `mihomo_profiles.profiles` entry is rejected before MMKV restore.
- [x] A backup with a non-string `mihomo_profiles.groups` or `.selected` entry is rejected before MMKV restore.
- [x] Existing valid native backup and malformed-string tests remain green.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.BackupAndImportSecurityTest.backupRestoreRejectsNonStringNativeProfilesAndGroupsBeforeMutation' --no-daemon --console=plain`
  → `MMKV restore must not run for non-string profiles expected:<0> but was:<1>` (`/tmp/ticket-18-red.log`).
- GREEN: focused non-string test plus existing corrupt/valid native backup tests passed (`/tmp/ticket-18-green.log`).
- Implementation: core `BackupManager.parse()` requires `mihomo_profiles.profiles`, `.groups`, and `.selected` entries to use type `s` before any restore editor can be committed.
