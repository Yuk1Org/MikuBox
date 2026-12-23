# 26: Preserve the active font when picking an invalid replacement

Type: task
Status: resolved
Blocked by: none

## What to build

`CustomFontManager.saveFontFile()` deletes every existing file in
`filesDir/custom_font` before reading or validating the replacement. Choosing an
unreadable, empty, or corrupt font file therefore returns `null` after the
previously valid font has already been deleted, while the custom-font preference
still says enabled.

Stage and validate the new font first, then replace the old font only after the
new payload has proven usable. A failed picker operation must leave both the
existing font bytes and font preferences intact.

## Acceptance criteria

- [x] Picking an unreadable or corrupt replacement returns `null` and preserves the existing font file and preferences.
- [x] Picking a valid replacement installs the new font, updates the display name, and removes the old font file.
- [x] Existing theme and backup font restore behavior remains green.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.BoundedThemeImportTest.pickingInvalidCustomFontPreservesExistingFontAndPreferences' --no-daemon --console=plain`
  → `Existing font file must survive a failed selection` (`/tmp/ticket-26-red2.log`).
- GREEN: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.BoundedThemeImportTest' --no-daemon --console=plain` → BUILD SUCCESSFUL (`/tmp/ticket-26-green2.log`).
- Implementation: `CustomFontManager.saveFontFile()` now stages the selected file, validates it, backs up existing font files, and atomically swaps the staged font into place; any failure restores the prior files and leaves font settings untouched.
