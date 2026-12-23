# 11: Validate backup fonts before replacing the active font

Type: task
Status: resolved
Blocked by: none

## What to build

Restoring a backup containing an invalid font deletes the existing
`filesDir/custom_font` files before validating the replacement. When
`CustomFontManager.restoreFontFile()` returns `null`, restore only disables the
custom-font switch and still reports `ImportResult.Success`, destroying the
previous valid font.

Validate and stage the backup font before replacing existing font files, and
make a corrupt backup font return `ImportResult.Error` while leaving the old
font and its settings intact.

## Acceptance criteria

- [x] A corrupt `fonts/font.ttf` backup entry returns `ImportResult.Error`.
- [x] The existing valid font bytes and custom-font preference remain intact
  after that failed restore.
- [x] A valid backup font still replaces the active font and enables it.
- [x] Existing theme import and backup round-trip tests remain green.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.BackupAndImportSecurityTest.backupRestore*' --no-daemon --console=plain`
  failed with `Corrupt backup font must fail import, got Success(restoredCount=1)`
  (`/tmp/tickets-10-11-red.log`).
- GREEN: `BackupAndImportSecurityTest.backupRestore*` → 7 tests passed; related `BackupAndImportSecurityTest` + `RegressionTest` → passed (`/tmp/tickets-10-12-related-green.log`).
- Implementation: `BackupManager` validates any bundled `fonts/` file before MMKV restore and returns `Error` on failure; `CustomFontManager.restoreFontFile()` validates/stages before atomically replacing managed font files and exposes `isValidFontFile()`.
