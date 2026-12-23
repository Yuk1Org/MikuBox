# 10: Restrict backup sound cleanup to managed sound files

Type: task
Status: resolved
Blocked by: none

## What to build

When a backup has no `sounds/<key>.bin`, restore currently takes the old
`PREF_CUSTOM_*_SOUND_URI` value from the restored settings and deletes its raw
`Uri.path` without checking the scheme or directory. A crafted or corrupted
backup can therefore delete any file readable by the app.

Only files that are canonical children of `filesDir/sounds` and referenced by a
`file://` URI may be deleted during restore.

## Acceptance criteria

- [x] A backup whose restored sound preference points at a file outside
  `filesDir/sounds` cannot delete that file.
- [x] Managed sound files under `filesDir/sounds` are still cleaned when the
  backup has no replacement sound.
- [x] Existing backup path traversal, size, and round-trip tests remain green.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.BackupAndImportSecurityTest.backupRestore*' --no-daemon --console=plain`
  failed with `Restore must not delete a file outside filesDir/sounds`
  (`/tmp/tickets-10-11-red.log`).
- GREEN: `BackupAndImportSecurityTest.backupRestore*` → 7 tests passed; related `BackupAndImportSecurityTest` + `RegressionTest` → passed (`/tmp/tickets-10-12-related-green.log`).
- Implementation: `BackupManager.restoreCustomSounds()` now calls `deleteManagedSoundFile()`, which requires a `file://` URI whose canonical target is inside `filesDir/sounds`.
