# Ticket 03: Tasker Insets/M3, Logcat Contrast & CheckUpdate Banner

Type: task
Status: resolved
Base: `main` @ `e84c17b` (`v0.2.15`)

## Scope

Owned files only:

- `mikuray-ui/src/main/res/layout/activity_base.xml`
- `app/src/main/java/com/miku/ray/ui/base/BaseActivity.kt`
- `mikuray-ui/src/main/res/layout/activity_tasker.xml`
- `app/src/main/java/com/miku/ray/ui/shortcut/TaskerActivity.kt`
- `app/src/main/java/com/miku/ray/ui/logcat/LogcatRecyclerAdapter.kt`
- `app/src/main/java/com/miku/ray/ui/checkupdate/CheckUpdateActivity.kt`
- `app/src/main/java/com/miku/ray/extension/_Ext.kt` (`showSnackbar` positioning only)
- `app/src/test/java/com/mikubox/mihomo/TaskerLogcatCheckUpdateTest.kt`
- `.scratch/full-ui-polish/issues/03-tasker-logcat-checkupdate.md`

## Defects

1. `TaskerActivity` toolbar sits under the status bar because `activity_base.xml` has no outer `main_content`, while `activity_tasker.xml` puts that id on the inner content. The screen also still uses legacy `SwitchCompat` / `@style/BrandedSwitch` and an empty toolbar title.
2. `LogcatRecyclerAdapter` hardcodes level colors. Warning `#FFA000` is `1.58:1` on light background `#E1E2EC`; error, info, debug, and verbose also fail `4.5:1` on that light background.
3. `CheckUpdateActivity` error/success banners use top `showSnackbar` placement and cover the back button and the top of the title.

## Acceptance

- Dispatching top=`96px` and bottom=`48px` leaves the Tasker toolbar top offset `>= 96px` and `listview` bottom padding `>= 48px`.
- `activity_tasker.xml` uses `MaterialSwitch` inside a rounded `MaterialCardView`, with no `@style/BrandedSwitch`.
- Tasker toolbar title comes from an existing string resource, not a hardcoded label. `title_tasker` is not present, so the screen uses `@string/app_name`.
- Logcat `E`/`F`/`W`/`I`/`D`/`V` colors reach WCAG contrast `>= 4.5:1` on `#E1E2EC`, resolved `?attr/colorBg`, `#121316`, and `#000000`.
- CheckUpdate error/success banners do not overlap the toolbar, app bar, or back-button vertical bounds.
- Existing Tasker selection, intent, and result behavior stays intact.

## Verification log

### Red

Command:

```
./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.TaskerLogcatCheckUpdateTest" --no-daemon --console=plain
```

Result: `4 tests completed, 4 failed`

- `taskerWindowInsetsKeepToolbarBelowStatusBarAndPadListBottom`: `Tasker toolbar must clear the status bar, topOffset=0 paddingTop=0 locationY=0`
- `taskerLayoutUsesMaterialSwitchCardAndVisibleTitle`: `activity_tasker.xml must use MaterialSwitch`
- `logcatLevelColorsMeetWcagContrastOnLightDarkAndAmoled`: `Logcat level E light contrast must be >= 4.5:1, was 2.86 fg=#fff44336 bg=#ffe1e2ec`
- `checkUpdateErrorAndSuccessBannersDoNotOverlapToolbarOrBackButton`: `error banner must not overlap the toolbar vertically, banner=Rect(16, 8 - 304, 140) toolbar=Rect(8, 0 - 312, 64)`

Baseline contrast on `#E1E2EC` before the color change: `E 2.86`, `W 1.58`, `I 2.16`, `D 1.79`, `V 2.08`.

### Green

Same Tasker/Logcat/CheckUpdate command after the fix: `BUILD SUCCESSFUL`, `TaskerLogcatCheckUpdateTest tests=4 failures=0 errors=0 skipped=0`.

Related suites, all `failures=0 errors=0`:

- `UiFeedbackAndWeatherTest` `tests=21`
- `IndicatorStyleAndUiSettingsTest` `tests=8`
- `DiagnosticLogExportTest` `tests=2`
- `MikuAppAutoUpdateGateTest` `tests=5`
- `Round5ThemeWeatherTest` `tests=21`
- `Round4UiStateTest` `tests=10`

`./gradlew :app:lintDebug --no-daemon --console=plain` finished `BUILD SUCCESSFUL` with no lint `Error`/`Fatal` entries.

`git diff --check` exited `0`.

No emulator run.

Implementation commit: `1770a37f2fdb28f6e4606271f1595ae234210a36`

## Notes

- `title_tasker` is absent, so the Tasker toolbar uses existing `@string/app_name`.
- `showSnackbar` now anchors at the bottom with navigation/system-bar margin, so CheckUpdate banners no longer cover the back button or title. Existing snackbar tests only look up `tv_snackbar_message` and still pass.
- CheckUpdateActivity itself did not need a source change after the banner placement fix.
