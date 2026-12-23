# 27: Preserve the previous custom banner character when copying a new image fails

Type: task
Status: resolved
Blocked by: none

## What to build

`SettingsActivity.SettingsFragment.saveCustomBannerCharacter()` deletes the
previous `settings_character_*.image` before reading the newly selected image.
If the provider cannot be read or copying fails, the method returns `null` while
the old preference URI still points at a deleted file, leaving the settings
card with a broken image.

Copy the new image to a temporary file first, and only replace/delete the old
managed file after the new image is complete. A failed selection must preserve
the previous file and preference target.

## Acceptance criteria

- [x] An unreadable replacement URI returns failure and preserves the previous custom character file.
- [x] A successful replacement writes a readable new file and replaces the old managed file.
- [x] Existing custom character selection and settings behavior remain unchanged.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.UiFeedbackAndWeatherTest.failedCustomBannerCharacterCopyPreservesExistingFile' --no-daemon --console=plain`
  → `Previous custom character file must survive failed copy` (`/tmp/ticket-27-red.log`).
- GREEN: same focused test passed (`/tmp/ticket-27-green.log`).
- Implementation: `saveCustomBannerCharacter()` now copies the selected image into a temporary managed file first, renames it into place, and only then deletes the previous file when it is a safe canonical child of `filesDir/banners`. Failed reads leave the old file untouched.
