# Ticket 06: 48dp Touch Targets, Row Constraints & Search Bar

Type: task
Status: resolved
Wave: 2

## Scope

Owned files only. Base `feat/full-ui-polish` after Wave 1.

- `mikuray-ui/src/main/res/layout/item_recycler_main.xml`
- `mikuray-ui/src/main/res/layout/item_recycler_main_grid.xml`
- `mikuray-ui/src/main/res/layout/item_recycler_sub_setting.xml`
- `mikuray-ui/src/main/res/layout/item_recycler_user_asset.xml`
- `mikuray-ui/src/main/res/layout/item_recycler_bypass_list.xml`
- `mikuray-ui/src/main/res/layout/activity_settings_search.xml`
- `mikuray-ui/src/main/res/layout/searchpreference_searchbar.xml`
- `app/src/test/java/com/mikubox/mihomo/TouchTargetsAndRowsTest.kt`
- `.scratch/full-ui-polish/issues/06-touch-targets-and-rows.md`

## Requirements

1. Raise list-row action buttons and the settings weather chip to at least 48dp touch targets, keeping icons visually inset and the main row usable at 320dp.
2. Constrain `tv_subscription_usage` to the card end so long usage text ellipsizes instead of overflowing.
3. Align the user-asset card corner radius to 16dp.
4. Keep the bypass package name on one line with ellipsis.
5. Raise search-bar clear/more buttons to 48dp and keep the Material 3 pill search field, without changing existing view IDs or `SearchPreferenceFragment` view types.

## Decisions

- Touch targets grow to 48dp boxes; icon buttons keep a centered 24dp glyph via 12dp padding.
- `tv_subscription_usage` stays `wrap_content` with `layout_constrainedWidth` and an end constraint, so short usage text does not stretch into a full-width pill.
- The settings weather chip keeps `layout_weather_chip` as a `LinearLayout` because `SettingsActivity` casts that ID. The search card grows just enough to hold the 48dp chip.
- Search field stays an `EditText` with IDs `search`, `clear`, `more`, and `search_card`.

## TDD

Red, production layouts still at `8a5d7d7`:

```
TouchTargetsAndRowsTest > settingsWeatherChipMeetsFortyEightDpAndKeepsSearchIds FAILED
    java.lang.AssertionError: settings weather chip width must be >= 48dp, was 0px (min 48px)
TouchTargetsAndRowsTest > subscriptionRowActionsMeetFortyEightDpAndUsageChipStaysInsideCard FAILED
    java.lang.AssertionError: subscription action 2131362361 width must be >= 48dp, was 40px (min 48px)
TouchTargetsAndRowsTest > mainRowActionButtonsMeetFortyEightDpAndKeepIds FAILED
    java.lang.AssertionError: main row action 2131362361 width must be >= 48dp, was 40px (min 48px)
TouchTargetsAndRowsTest > searchPreferenceBarKeepsEditTextIdsAndFortyEightDpActions FAILED
    java.lang.AssertionError: search clear width must be >= 48dp, was 40px (min 48px)
TouchTargetsAndRowsTest > bypassPackageNameStaysSingleLineWithEllipsis FAILED
    java.lang.AssertionError: package name must stay on one line expected:<1> but was:<3>
TouchTargetsAndRowsTest > userAssetRowUsesSixteenDpCardAndFortyEightDpActions FAILED
    java.lang.AssertionError: user asset card corner radius must be 16dp expected:<16.0> but was:<14.0>
TouchTargetsAndRowsTest > mainGridMoreButtonMeetsFortyEightDpAndKeepsIds FAILED
    java.lang.AssertionError: grid more button width must be >= 48dp, was 32px (min 48px)
7 tests completed, 7 failed
```

Green:

```
./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.TouchTargetsAndRowsTest'
BUILD SUCCESSFUL
TouchTargetsAndRowsTest tests=7 failures=0 errors=0
```

## Verification

```
./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.UiFeedbackAndWeatherTest' --tests 'com.mikubox.mihomo.NavigationAndSearchTest' --tests 'com.mikubox.mihomo.GeoAssetsTest' --tests 'com.mikubox.mihomo.ProtocolFormsAndCleanupTest' --tests 'com.mikubox.mihomo.SchemesAndSubRefreshTest'
UiFeedbackAndWeatherTest tests=21 failures=0 errors=0
NavigationAndSearchTest tests=7 failures=0 errors=0
GeoAssetsTest tests=13 failures=0 errors=0
ProtocolFormsAndCleanupTest tests=6 failures=0 errors=0
SchemesAndSubRefreshTest tests=9 failures=0 errors=0

./gradlew :app:lintDebug
BUILD SUCCESSFUL
0 errors, 273 warnings

git diff --check
clean
```

Emulator was not run.

## Commit

SHA: 7871453adfebfcac5c89d500567a2f72896ff1f7

