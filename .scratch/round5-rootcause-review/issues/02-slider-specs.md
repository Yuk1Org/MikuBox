# Ticket 02: Single source of truth for slider specs

Type: bug
Status: resolved
Spec: `.scratch/round5-rootcause-review/spec.md`
Report: `~/Library/Application Support/orca/agy-sessions/2d45aaa80d60a402478f9cc60fda50cb/brain/08db2000-df20-4986-9662-8b14fec4ac59/scratch/round5/audit_q3_ui_rootcause_tests.md` — F-02, R-04, T-04 (slider half)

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

## Comments

### 2026-12-29 — Test-axis acceptance follow-up (commit `f4c7b1a`, base `6ee039c`)

Spec-axis acceptance passed; Standards-axis acceptance reported 4 `WEAK_OR_FAKE_TEST` issues in the test-only vertical slice. Production code was clean and unchanged in this pass. Findings addressed:

1. **`assertSlidersMatchSpecs` now asserts exact `stepSize` and snapped-seed persistence for all 11 dialogs.** `SliderDialogCase` carries `SliderBounds(min, max, step)` built from `UiPrefSpecs` (`floatBounds`/`intBounds`); `assertSlidersMatchSpecs` asserts `slider.stepSize == spec.step` in addition to `valueFrom`/`valueTo`/tick. After OK, each key is compared to the exact snapped seed tick: font `1.234 -> 1.25`, blur bottom radius `99.3 -> 25`, particles frame delay `10.3 -> 10`, particles line length `-12 -> 20`, density `12 -> 10`, radius min `99 -> 10`, radius max `99 -> 20`, snowflakes opacity `0.12 -> 0.10`, size `3.33 -> 2.0`, life `99 -> 30`, wind `9 -> 3`, banner character margin bottom `14.6 -> 15`, banner height `173 -> 175`, selected dim `93 -> 90`, DPI `1 -> minDpi`, plus the remaining keys in `sliderDialogCases()`. The post-open slider value is no longer used as the persistence oracle.
2. **`scenarioBaseActivityAndDpiSpecs` now asserts applied `Configuration` after real `BaseActivity.attachBaseContext` + `applyOverrideConfiguration`.** Seeds `PREF_CUSTOM_DPI=1` / `PREF_APP_FONT_SIZE=10000`, then `99999` / `0.01`, asserting `densityDpi` and `fontScale` on both `baseContext.resources.configuration` and the override `Configuration`; also seeds off-step font `1.234` and asserts the applied `fontScale == 1.25`.
3. **`scenarioThemeImportSharedSpecs` now imports an off-step/out-of-range payload.** The `.mikutheme` carries crafted values for every slider key; the test asserts `PREF_CUSTOM_DPI` clamps to the UiPrefSpecs upper bound, every int/float slider key lands on its `UiPrefSpecs` tick within bounds, exact snap examples (`0.12 -> 0.10`, `14.6 -> 15` for frame delay and banner margin bottom, `12 -> 10` density, `1.234 -> 1.25` font), and `radiusMin <= radiusMax` normalization (`4.0`, `4.0`).
4. **`scenarioParticlesRadiusNormalization` first half now seeds a normal inverted pair through the dialog UI/save path.** Seeds `radiusMin=10`, `radiusMax=4` (both valid ticks), opens the real `ParticlesSettingsDialog`, asserts sliders preserve `10 > 4`, clicks OK, and asserts normalized `4.0`/`4.0`; the second half (inverted sliders forced to `10`/`4`) is kept.

**Revert-sensitivity demonstrated (temporary production edits, then restored):**
- `FontSizeSliderDialog` stepSize drift (`0.1f`): fails on `stepSize expected:<0.05> but was:<0.1>` / Material `IllegalStateException`.
- `FontSizeSliderDialog` open snap removed: fails with `Value(1.234) must be equal to valueFrom(0.5) plus a multiple of stepSize(0.05)`.
- `SnowflakesSettingsDialog` open clamp removed: fails with `Slider value(99.0) ... lower or equal to valueTo(3.0)`.
- `SnowflakesSettingsDialog` opacity `stepSize` drift (`0.01f`): fails `Snowflakes slider[3] stepSize expected:<0.05> but was:<0.01>`.
- `ParticlesSettingsDialog` save normalization removed (`saveAll` writes raw values): fails `Saved radiusMin=10.0 must be <= radiusMax=4.0`.
- `ParticlesSettingsDialog` open clamp removed: fails `IllegalStateException: Value(10.3) must be equal to valueFrom(0.0) plus a multiple of stepSize(1.0)`.
- `UiPrefSpecs.normalizeParticleRadii` made a no-op: fails the particles radius scenario and theme-import radius ordering.
- `UiPrefSpecs.snapToStep` clamping-without-snapping: fails the dialog scenario, `snapToStepHandles...`, and theme-import tick checks.
- `BaseActivity.attachBaseContext` clamp removed: fails `expected:<120> but was:<1>`; font clamp removed separately fails `expected:<1.5> but was:<10000.0>`.
- `BaseActivity.applyOverrideConfiguration` clamp removed: fails `expected:<120> but was:<1>`; font clamp removed separately fails `expected:<1.5> but was:<10000.0>`.
- `ThemeShareManager.sanitizeFloatSetting` bypassed: fails `Imported float slider pref_blur_bottom_radius=99.3 must lie in [0.0, 25.0]`.
- `ThemeShareManager.sanitizeIntSetting` bypassed: fails `Imported custom DPI must clamp to the UiPrefSpecs upper bound expected:<200> but was:<99999>`.

**Verification (final, after restoring all production files):** `./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.Round5ThemeWeatherTest" --tests "com.mikubox.mihomo.BackupAndThemeSafetyTest" --console=plain` — `Round5ThemeWeatherTest` 12 tests / 0 failures, `BackupAndThemeSafetyTest` 11 tests / 0 failures. Only `app/src/test/java/com/mikubox/mihomo/Round5ThemeWeatherTest.kt` (plus this Comments section) changed; no production files modified, no push/tag.

### 2026-12-29 — Final acceptance fix (commit `846c967`, base `f4c7b1a`)

Remaining standards finding fixed: `scenarioBaseActivityAndDpiSpecs` no longer uses `BaseActivity::class.java.getDeclaredMethod("attachBaseContext", …)` reflection (nor `isAccessible = true`); `TestClampedBaseActivity` now exposes `attachForTest(base: Context) = attachBaseContext(base)` and the scenario invokes it directly on each bare activity instance. The same helper replaces the reflective `attach` invocation in `baseActivityClampsExtremeDpiAndFontScaleBeforeApplyingConfiguration`. All `Configuration` assertions (`densityDpi`, `fontScale`, override `Configuration`, off-step `1.234 -> 1.25`) and the Robolectric `buildActivity(...).setup().pause().stop().destroy()` lifecycle check are unchanged and pass.

Verification: `./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.Round5ThemeWeatherTest" --tests "com.mikubox.mihomo.BackupAndThemeSafetyTest" --console=plain` — `Round5ThemeWeatherTest` 12 tests / 0 failures, `BackupAndThemeSafetyTest` 11 tests / 0 failures. Only `app/src/test/java/com/mikubox/mihomo/Round5ThemeWeatherTest.kt` and this Comments section changed; no production files modified, no push/tag.

## Answer

11 个滑块对话框及配置使用方共用规格。`846c967` 通过测试子类调用真实配置入口，两组定向测试分别为 12/12 和 11/11。 Standards 与 Spec 复核通过，已纳入 [集成验收](../spec.md)。
