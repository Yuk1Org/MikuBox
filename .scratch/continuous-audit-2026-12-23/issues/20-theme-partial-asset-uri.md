# 20: Clear preferences for assets omitted by a theme

Type: task
Status: resolved
Blocked by: none

## What to build

Theme import replaces all banner and sound assets but only writes preferences for
assets present in the imported file. If a theme contains only a font (or omits a
banner that was previously configured), `commitStagedAssets()` deletes the old
file and leaves the old URI preference pointing at it. The home and profile
banners then silently fall back to defaults while settings still claim the old
asset exists.

Clear every banner/sound preference that the imported theme does not replace,
and keep the existing atomic rollback behavior on failure.

## Acceptance criteria

- [x] A theme that omits a previously configured banner clears that banner preference and removes its old managed file.
- [x] A theme that includes a replacement banner still points at the new file.
- [x] Existing invalid/corrupt font and rollback tests remain green.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.BoundedThemeImportTest.themeOmittingBannerClearsItsPreference' --no-daemon --console=plain`
  → `Omitted banner preference must not keep a dangling URI expected:<[]> but was:<[file:///.../theme_home_banner_old.jpg]>` (`/tmp/ticket-20-red.log`).
- GREEN: all `BoundedThemeImportTest` tests passed (`/tmp/ticket-20-green.log`).
- Implementation: `ThemeShareManager.commitStagedAssets()` clears every banner/sound preference omitted by the imported theme after writing the replacements, while retaining the existing settings snapshot rollback on failure.
