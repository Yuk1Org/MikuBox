# Ticket 02: Home RoutingModeView, Clearance, Tab Strip & Landscape

Type: task
Status: resolved
Wave: 2

## Scope
Owned files:
- `app/src/main/java/com/miku/ray/ui/main/RoutingModeView.kt`
- `app/src/main/java/com/miku/ray/ui/main/GroupServerFragment.kt`
- `mikuray-ui/src/main/res/layout/fragment_group_server.xml`
- `mikuray-ui/src/main/res/layout/activity_main.xml`
- `mikuray-ui/src/main/res/layout-land/activity_main.xml`
- `app/src/main/java/com/miku/ray/ui/main/MainActivity.kt` (`setupGroupTab` / `refreshTabBadges` / `tab_group` / `RoutingModeView` wiring + layout-land compatibility)
- `app/src/test/java/com/mikubox/mihomo/RoutingModeAndHomeLayoutTest.kt`
- `.scratch/full-ui-polish/issues/02-home-mode-bar-and-landscape.md`

## Requirements
1. `RoutingModeView` label color follows the sliding pill's real overlap, including `refreshTheme()` and RTL.
2. Pill geometry uses exact thirds so the last segment has no 1-2px gap; corner radius is 22dp.
3. Home list and grid padding clear `routing_mode` height + bottom margin + gap, with no 32dp list-mode subtraction.
4. Home `tab_group` inflates and syncs through `TabStripSupport`, with wrap-content height and horizontal fading edges.
5. `btn_add_sub` has a content description; horizontal `view_pager` has no vertical scrollbar.
6. Landscape `activity_main` keeps every home view ID and leaves a usable viewport between `tab_group` and the bottom overlays.
7. 320dp portrait keeps header text readable and list clearance above the bottom overlays.

## TDD Slices
1. Mid-slide overlap tinting.
2. Odd-width LTR/RTL pill geometry and 22dp radius.
3. List-mode bottom clearance.
4. Home layout a11y, scrollbar, and fontScale 1.5 tab strip.
5. Landscape layout inflation and overlay clearance.

## Comments

Resolved with overlap-based `RoutingModeView` coloring, exact pill thirds, list/grid clearance, home `TabStripSupport` wiring, and a compact landscape home layout.

`fragment_group_server.xml` already used `clipToPadding=false`; the 32dp list-mode deficit lived in `GroupServerFragment.syncButtonMarginWithBottomStatus()`, so that subtraction was removed and both modes now pad `routing_mode` height + overlay bottom inset + 16dp gap.

Landscape keeps every `ActivityMainBinding` id, shortens the header, and places `routing_mode` beside `blur_bottom_status`. `MainActivity` skips the portrait stacked margin in landscape and caps banner/header padding so the compact chrome stays intact.

## Verification

### Red

Command:
`./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.RoutingModeAndHomeLayoutTest"`

Production code still at `8a5d7d7`. 6 tests, 6 failures:
- `routingModeMidSlideKeepsUncoveredLabelReadableAndBlendsWithPillOverlap`: `Global must not flip to full colorOnPrimary while the pill still sits on Rule; color=#FFFFFFFF covered=#FFFFFFFF`
- `routingModeOddWidthPillCoversLastSegmentInLtrAndRtlWithTwentyTwoDpRadius`: `ltr width=302 Rule pill must start at the track's left edge, left=193.33333`
- `groupServerListModePadsAtLeastRoutingModeHeightPlusBottomMargin`: `padding=142 minimum=174 height=60 margin=114`
- `homeLayoutExposesAddSubscriptionDescriptionDropsPagerScrollbarAndGrowsTabsAtLargeFont`: `btn_add_sub must expose a localized contentDescription`
- `landscapeHomeLayoutInflatesRequiredIdsAndKeepsModeBarOffTheTabStrip`: `Landscape bottom overlay must stay compact (~72-120dp), overlayHeight=173.33333dp`
- `narrowPortraitHomeKeepsHeaderReadableAndListClearOfBottomOverlays`: `320dp greeting must remain on screen`

### Green

- `./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.RoutingModeAndHomeLayoutTest"` passed 6/6.
- Related suites passed: `MainActionsAndDedupTest` 12/12, `MainThreadProviderIoTest` 2/2, `Round5UiLifecycleTest` 26/26, `Round5ThemeWeatherTest` 21/21, `Round5CoreServicesTest` 21/21, `RoutingAndSubInsetsTest` 3/3, `ProgrammaticDialogsTest` 4/4, `ProxyGroupsAndTabStripTest` 9/9.
- `./gradlew :app:lintDebug` finished with 0 errors.
- `git diff --check` was clean.
- Emulator `eta34` was not run.
- Implementation commit: `80f2b0eaa9e05f1604617aa8f42f11c25c07659c`.
