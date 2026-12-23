# 37: Bound managed asset deletion to app-owned directories

Type: task
Status: resolved
Blocked by: none

## What to build

The banner, sound, theme-banner, custom-character, and theme-import cleanup
paths delete old preferences with broad URI handling: any `file://` path is
deleted directly, and any non-file URI is sent to
`contentResolver.delete()`. A stale or imported preference pointing outside
`filesDir/banners` or `filesDir/sounds` can therefore delete an unrelated
local file or provider record, and a theme import can delete an external
`file://` banner/sound asset.

Route every managed cleanup through one canonical directory-bound helper that
accepts only regular files directly inside the expected app-owned directory
and never invokes provider deletion for an old preference.

## Acceptance criteria

- [x] Theme import does not delete external `file://` banner or sound files.
- [x] Banner and About theme-banner cleanup preserve external files while deleting managed files.
- [x] Sound cleanup never calls `contentResolver.delete()` for a stale `content://` URI.
- [x] Custom banner character cleanup preserves an external file.
- [x] Existing backup sound safety tests remain green.

## Answer

- RED: `ManagedAssetDeletionTest` failed on all three initial cases:
  external banner survived false, external banner cleanup deleted the victim,
  and sound cleanup called provider delete (`/tmp/ticket-37-red4.log`).
- GREEN: all five managed-deletion tests passed after adding
  `ManagedAssetFiles` and routing Banner, Alert, AboutUpdate, Settings,
  ThemeShareManager, and BackupManager cleanup through it
  (`/tmp/ticket-37-green3.log`).
