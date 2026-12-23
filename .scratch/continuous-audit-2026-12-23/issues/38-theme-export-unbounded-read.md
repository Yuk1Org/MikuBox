# 38: Bound theme export asset reads and total document size

Type: task
Status: resolved
Blocked by: none

## What to build

`ThemeShareManager.exportTo()` reads each banner and sound through `readBytes()`
and only checks the 12 MiB asset cap after the whole stream is already in memory.
It also serializes an unbounded document, so a theme can export successfully but
be rejected by the app's own 50 MiB import limit.

## Acceptance criteria

- [x] Oversized provider-backed banner/sound export reads at most the asset cap plus one byte and omits the asset.
- [x] Custom-font export uses the same bounded read path.
- [x] Export rejects a document above the import limit before writing any bytes.
- [x] Existing bounded import and valid theme import tests remain green.

## Answer

- RED: `BoundedThemeImportTest.themeExportStopsReadingOversizedAssetAtCap`
  and `themeExportRejectsDocumentThatExceedsImportLimit` failed because export
  read past 12 MiB and wrote an over-limit document (`/tmp/ticket-38-red1.log`).
- GREEN: `ThemeShareManager` now streams assets through a 12 MiB+1 bounded read,
  serializes once, enforces the 50 MiB document cap before opening the output,
  and writes the bytes atomically in one call. Both tests and the full suite pass
  (`/tmp/ticket-38-green1.log`, `/tmp/full-unit-38.log`).
