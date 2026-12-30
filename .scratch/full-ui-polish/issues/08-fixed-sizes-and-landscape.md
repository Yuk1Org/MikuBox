# Ticket 08: Fixed Sizes, Welcome Landscape & Minor A11y

Type: task
Status: resolved
Base: `feat/full-ui-polish` after Wave 1
Wave: 2

## Scope

Owned files:

- `mikuray-ui/src/main/res/layout/item_weather_daily.xml`
- `mikuray-ui/src/main/res/layout/item_weather_hourly.xml`
- `mikuray-ui/src/main/res/layout/activity_weather_forecast.xml`
- `mikuray-ui/src/main/res/layout/uwu_banner_settings.xml`
- `mikuray-ui/src/main/res/layout/uwu_activity_welcome.xml`
- `mikuray-ui/src/main/res/layout-land/uwu_activity_welcome.xml`
- `mikuray-ui/src/main/res/layout/item_font_picker.xml`
- `mikuray-ui/src/main/res/layout/item_theme_color.xml`
- `mikuray-ui/src/main/res/layout/activity_library.xml` (verified only; not changed)
- `app/src/test/java/com/mikubox/mihomo/FixedSizesAndLandscapeTest.kt`
- `.scratch/full-ui-polish/issues/08-fixed-sizes-and-landscape.md`

## Requirements

1. Daily weather cards use `wrap_content` width with `minWidth` 72dp and horizontal padding so long weekday labels can grow.
2. Hourly temperature pills use `wrap_content` with `minWidth` 40dp, `minHeight` 32dp, and padding so 3-digit or negative temperatures can grow.
3. Weather hourly and daily lists fade clipped horizontal edges.
4. Settings banner keeps a 250dp portrait minimum and wraps taller text instead of clipping at `fontScale 1.5` / 320dp.
5. Landscape welcome keeps every portrait view ID, places content beside the artwork, and keeps CTAs inside a 914x411dp viewport.
6. Portrait welcome keeps CTAs visible at 320dp / `fontScale 1.5`.
7. Font picker check icon is decorative for accessibility.
8. Theme swatches keep the dialog-provided `contentDescription`; decorative inner views stay hidden from accessibility.

## Verification log

### Red

Command:

```
./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.FixedSizesAndLandscapeTest" --no-daemon --console=plain
```

Result: 7 tests completed, 6 failed.

- `dailyWeatherItemUsesWrapContentWidthWithSeventyTwoDpMinimum` failed with `Daily weather item width must be WRAP_CONTENT so long weekday labels can grow expected:<-2> but was:<72>`.
- `hourlyWeatherTempPillUsesWrapContentWithMinimumSize` failed with `Hourly temperature pill width must be WRAP_CONTENT expected:<-2> but was:<40>`.
- `weatherForecastHorizontalListsUseSubtleFadingEdges` failed with `Hourly forecast list must fade clipped horizontal edges`.
- `settingsBannerDoesNotClipTextAtLargeFontAndNarrowWidth` failed with `Settings banner height must wrap content instead of staying locked at 250dp expected:<-2> but was:<250>`.
- `landscapeWelcomeInflatesWithPortraitIdsAndFitsShortViewport` failed with `Landscape welcome page must sit beside artwork instead of filling the portrait width, page=914 root=914`.
- `fontPickerCheckIconIsHiddenFromAccessibility` failed with `Decorative font picker check icon must be ignored by accessibility expected:<2> but was:<0>`.
- `portraitWelcomeKeepsCtaVisibleAtNarrowWidthAndLargeFont` already passed on the portrait layout before the scroll and skip-button safety change.

A later check against the old hourly pill also failed with `Hourly pill must grow past 40dp when the temperature needs 80dp, pill=40`.

### Green

- `./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.FixedSizesAndLandscapeTest" --tests "com.mikubox.mihomo.ThemeColorAndScannerA11yTest" --no-daemon --console=plain` passed `FixedSizesAndLandscapeTest` 7/7 and `ThemeColorAndScannerA11yTest` 5/5.
- XML: `FixedSizesAndLandscapeTest` `tests="7" failures="0" errors="0"`; `ThemeColorAndScannerA11yTest` `tests="5" failures="0" errors="0"`.
- `./gradlew :app:lintDebug --no-daemon --console=plain` finished with 0 errors. Lint reported 273 issues and 0 Error/Fatal findings.
- `git diff --check` was clean.
- `activity_library.xml` was left unchanged. `LibraryActivity` already uses `BaseActivity` edge-to-edge insets and `LibsBuilder().withEdgeToEdge(true)`.
- `ThemeColorDialog` already sets each swatch `contentDescription`. Inner circle and check views are marked `importantForAccessibility="no"`.
- Emulator was not run.
- Implementation commit: `23156d1674089ac665a23247a12a4e1f92f991f6`.

## Comments

Resolved with wrap-content weather and banner sizes, a landscape welcome layout, and decorative accessibility flags.
