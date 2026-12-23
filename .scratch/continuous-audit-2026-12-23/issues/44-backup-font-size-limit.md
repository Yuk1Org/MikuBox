# 44: Enforce the custom-font size limit during backup restore

Type: task
Status: resolved
Blocked by: none

## What to build

Normal font import caps files at 16 MiB through `ManagedAssetFiles`, but backup
restore only validates the font signature and typeface. A crafted backup can
therefore install a font larger than the UI allows. The validation also runs
after MMKV and native profiles have already been restored, so rejecting the
font leaves a partially applied restore.

## Acceptance criteria

- [x] Backup restore rejects a font larger than `ManagedAssetFiles.MAX_FONT_BYTES` before touching MMKV or native state.
- [x] `CustomFontManager.restoreFontFile` independently refuses oversized inputs.
- [x] Existing valid and corrupt-font restore tests remain green.

## Answer

- RED: `BackupAndImportSecurityTest.backupRestoreRejectsOversizedFontBeforeMutatingState`
  returned `Success(restoredCount=1)` for a font just over 16 MiB
  (`/tmp/ticket44-red.log`).
- GREEN: backup preflight checks `MAX_FONT_BYTES` together with
  `isValidFontFile`, before the destructive MMKV/native restore; the lower-level
  font installer enforces the same cap (`/tmp/ticket44-green.log`).
