# 08: Validate and stage theme imports before replacing existing assets

Type: task
Status: resolved
Blocked by: none

## What to build

Theme import validates only that assets are decodable base64, then deletes all
existing assets before processing them. An invalid font extension or corrupted
font can therefore erase the current theme and still report success.

Validate every asset before any mutation, require a known valid font extension
and successful font restore, and stage new files so failures leave old files and
preferences untouched.

## Acceptance criteria

- [x] A theme with an unsupported font extension returns `Error` and leaves existing assets/settings unchanged.
- [x] A corrupt font payload returns `Error` and leaves existing assets/settings unchanged.
- [x] Valid font/banner/sound imports still succeed and replace previous assets.
- [x] Oversized stream and UTF-8 boundary tests remain green.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests com.mikubox.mihomo.BoundedThemeImportTest --no-daemon --console=plain` → invalid/corrupt font and replacement assertions failed (`/tmp/tickets-08-09-red.log`).
- GREEN: focused run → 5 tests passed; full `:app:testDebugUnitTest` → 178 tests, 0 failures.
- Implementation: `ThemeShareManager` validates all assets and loads font payloads before mutation, stages files, returns/cleans all installed files on late failure, preserves old assets/settings, and restores font/settings on failure; oversized stream and UTF-8 boundary coverage remains green.
