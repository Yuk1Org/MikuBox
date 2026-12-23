# 39: Bound provider-backed asset imports before writing to app storage

Type: task
Status: resolved
Blocked by: none

## What to build

Banner, theme-banner, sound, custom-character, and custom-font imports copy an
untrusted provider stream directly into app storage with `copyTo` and no byte
cap. A provider can make the app persist an arbitrarily large file before any
format validation runs.

## Acceptance criteria

- [x] Oversized banner/theme-banner/custom-character imports fail without leaving temp or target files.
- [x] Oversized sound and custom-font imports preserve the previous managed asset and preferences.
- [x] Reads stop at the configured cap plus one byte, and existing valid imports remain green.

## Answer

- GREEN: `ManagedAssetFiles.copyBounded` enforces 12 MiB image/sound and 16 MiB
  font caps, and Banner/About/Alert/Settings/CustomFontManager now stream through
  it. `BoundedAssetImportTest` verifies cap+1 reads, no partial files, and that
  existing managed assets/preferences survive oversize input.
  Focused tests, full unit suite, lint, locale coverage, and Go bridge all pass
  (`/tmp/ticket-39-green4.log`, `/tmp/full-unit-39.log`).
