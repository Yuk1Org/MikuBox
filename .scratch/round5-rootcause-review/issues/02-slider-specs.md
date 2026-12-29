# Ticket 02: Single source of truth for slider specs

Type: bug
Status: ready-for-agent
Spec: `.scratch/round5-rootcause-review/spec.md`
Report: `/Users/hill/Library/Application Support/orca/agy-sessions/2d45aaa80d60a402478f9cc60fda50cb/brain/08db2000-df20-4986-9662-8b14fec4ac59/scratch/round5/audit_q3_ui_rootcause_tests.md` — F-02, R-04, T-04 (slider half)

## Root cause

Slider bounds/steps are duplicated across 4 layers (`AppConfig`, `mikuray-ui` XML, `ThemeShareManager`, 8 slider dialogs), UI runtime helpers (`snapToStep`, `clampCustomDpi`, `clampFontScale`) were misplaced inside `ThemeShareManager` (a theme serializer), 3 sibling dialogs (`DpiSliderDialog`, `BlurIntensityDialog`, `HeaderTopRowPaddingDialog`) still use raw `.coerceIn` with no shared spec (`DpiSliderDialog` can divide by `systemDpi == 0`), `ParticlesSettingsDialog` can save `radiusMin > radiusMax`, and `SnowflakesView.configure()` caps `lifeMultiplier` at `12f` while `AppConfig`/XML/theme allow `30f`.

## Required root-cause design

1. Extract a single `UiPrefSpecs` (in `com.miku.ray.util` or `com.miku.ray.config`, **not** `ThemeShareManager`) defining typed `FloatSliderSpec(key, min, max, step, default)` / `IntSliderSpec` entries plus `clampCustomDpi` and `clampFontScale` with one consistent snap-vs-clamp policy. Include blur min/max/default constants instead of magic literals.
2. Drive `slider.valueFrom`, `slider.valueTo`, `slider.stepSize`, and `slider.value` from `UiPrefSpecs` in all 11 dialogs (the 8 modified + the 3 missed siblings). Align XML bounds where needed to avoid drift.
3. Reuse the same specs in `ThemeShareManager`, `BaseActivity`, and `SnowflakesView.configure()` (fixing `lifeMultiplier` cap to `30f`).
4. Enforce `radiusMin <= radiusMax` directly in `ParticlesSettingsDialog` on save (not only during theme import).
5. Keep `BackupAndThemeSafetyTest.kt`'s `1.75f -> 1.8f` expectation consistent with `dialog_snowflakes_settings.xml` `stepSize=0.1`.

## Agreed seams & vertical tests (red → green)

Add a parameterized Robolectric test that opens all 11 slider dialogs after seeding off-step/out-of-range MMKV values, asserting:
- no Material `BaseSlider` `IllegalStateException` on inflation/`setValue`;
- persisted preference lands on the spec tick within `[min, max]`;
- `ParticlesSettingsDialog` rejects/normalizes `radiusMin > radiusMax`;
- `SnowflakesView.configure()` accepts `lifeMultiplier = 30f`.

Hidden acceptance cases authored outside the implementing worker.

## Exclusive file ownership

- `app/src/main/java/com/miku/ray/util/ThemeShareManager.kt` (remove moved UI helpers)
- `app/src/main/java/com/miku/ray/ui/base/BaseActivity.kt`
- all 11 `app/src/main/java/com/miku/ray/ui/dialog/*SliderDialog.kt` and `ParticlesSettingsDialog.kt`, `SnowflakesSettingsDialog.kt`, `BannerCharacterLayoutDialog.kt`
- `app/src/main/java/com/miku/ray/widget/SnowflakesView.kt` (only `configure()` clamp; F-06 threading handled in Ticket 04)
- `mikuray-ui/src/main/res/layout/dialog_*_slider*.xml`, `dialog_snowflakes_settings.xml`, `dialog_blur_intensity.xml`, `dialog_blur_bottom_intensity.xml`
- `app/src/test/java/com/mikubox/mihomo/Round5ThemeWeatherTest.kt` (slider tests only)

Do not touch `WindowBlurUtils.kt`, `WeatherHelper.kt`, `MainViewModel.kt`, or `Round5UiLifecycleTest.kt`.

## Verification

`ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.Round5ThemeWeatherTest" --tests "com.mikubox.mihomo.BackupAndThemeSafetyTest" --console=plain`

Commit on child branch as `Yuk1Org <admin@yuk1.org>` (author + committer). Do not push or tag. Report `worker_done` with branch, commit, test counts, and revert-sensitivity note.
