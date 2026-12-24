# Batch 01: Indicator Style, UI Settings Logic, Secondary Controls, and Maintainer Rebrand

Type: bug
Status: resolved
Resolution: Integrated as `74cd7db` (from child commit `3976f1fe`). Worker RED→GREEN `IndicatorStyleAndUiSettingsTest` (8/8), `ExitPickerPanelTest` (1/1), `locale-coverage.py --ci` OK; full integrated suite `317/317` passed.
Owner: Orca worker `fix-indicator-ui`

## What to fix (root cause only)
1. **Wire `pref_indicator_style` / `IndicatorStyleBottomSheet`** in `BannerSettingsActivity.kt`:
   - In `setupSelectedBannerPreferences()`, attach `indicatorStyle?.setOnPreferenceClickListener` to open `IndicatorStyleBottomSheet(requireContext()) { SettingsChangeManager.notifyUiCustomizationChanged() }.show()` and return `true`.
2. **Fix inverted toggles in `UiSettingsActivity.kt`**:
   - `isNightModeAfterChange()`: `"1"` is Light (`false`), `"2"` is Dark (`true`) (matching `arrays.xml` and `SettingsManager.kt`).
   - `dynamicColor` change listener (line ~297): `!enabled && !disableHomeBannerEnabled()` (missing `!`).
3. **Align `pref_show_isp_info` default & invalidate cache**:
   - Align `pref_ui_home.xml` default (`true`) with `SpeedtestManager.kt:134` (so fresh install UI matches actual behavior — wait: check `HomeSettingsActivity` too!).
   - In `HomeSettingsActivity.kt`, attach a change listener on `PREF_SHOW_ISP_INFO` that calls `ExitIpSnapshot.invalidate()`.
4. **Fix `CheckUpdateActivity.kt`**:
   - Make `binding.checkUpdateCard` toggle `binding.checkPreRelease.isChecked` on click.
5. **Fix `ExitPickerPanel.kt`**:
   - Update category pill text color (`onAccent` vs `variant`) and typeface (bold vs normal) whenever selection changes in `categoryRow()`.
6. **Fix `AlertSettingsActivity.kt`**:
   - `customSoundSummary(preferenceKey)` must return `R.string.summary_pref_custom_disconnect_sound` when `preferenceKey == AppConfig.PREF_CUSTOM_DISCONNECT_SOUND_URI`, and `summary_pref_custom_connect_sound` otherwise.
7. **Align `pref_banner_settings_character` default**:
   - Align `mikuray-ui/src/main/res/xml/pref_settings.xml` default with `AppConfig.PREF_BANNER_SETTINGS_CHARACTER_DEFAULT` (`uwu_banner_miku_v2`).
8. **Rebrand `uwu_maintainer` static card strings** in `mikuray-ui/src/main/res/{values,values-zh-rCN,values-in,values-ru}/strings.xml` to MikuBox / Yuk1Org (`https://github.com/Yuk1Org/MikuBox` mentioned cleanly). Keep `python3 tools/locale-coverage.py --ci` green!

## Strict file ownership (do NOT touch files outside this list)
- `app/src/main/java/com/miku/ray/ui/preference/activity/BannerSettingsActivity.kt`
- `app/src/main/java/com/miku/ray/ui/preference/activity/UiSettingsActivity.kt`
- `app/src/main/java/com/miku/ray/ui/preference/activity/HomeSettingsActivity.kt`
- `app/src/main/java/com/miku/ray/ui/preference/activity/AlertSettingsActivity.kt`
- `app/src/main/java/com/miku/ray/ui/checkupdate/CheckUpdateActivity.kt`
- `app/src/main/java/com/miku/ray/ui/main/ExitPickerPanel.kt`
- `mikuray-ui/src/main/res/xml/pref_ui_home.xml`
- `mikuray-ui/src/main/res/xml/pref_settings.xml`
- `mikuray-ui/src/main/res/values*/strings.xml` (ONLY `uwu_maintainer` keys)
- NEW test file: `app/src/test/java/com/mikubox/mihomo/IndicatorStyleAndUiSettingsTest.kt` (unique `instrumentedPackages`!)
- Note: Do NOT edit `ExitPickerPanelTest.kt` or `UiFeedbackAndWeatherTest.kt` unless broken by your fix.

## Verification & commit
- Write RED→GREEN vertical tests in `IndicatorStyleAndUiSettingsTest.kt` covering all 7 behavioral fixes above (plus `python3 tools/locale-coverage.py --ci`).
- Run `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.IndicatorStyleAndUiSettingsTest" --tests "com.mikubox.mihomo.ExitPickerPanelTest" --console=plain` and `python3 tools/locale-coverage.py --ci`.
- Commit on your child branch as `Yuk1Org <admin@yuk1.org>` (verify `git var GIT_AUTHOR_IDENT` and `git var GIT_COMMITTER_IDENT`, no personal names/emails/trailers). Do NOT push or tag.

## Deliverable
Report back with `worker_done`: child worktree path, branch, commit hash, exact test/locale results, and summary of each fix.

Placement: this machine (local), the user requested Orca orchestration for scanning and fixing all dead entries.
