# Ticket 11: RoutingModeView Pill Clip-Mask & Landscape Dock Fix

Type: task
Status: resolved
Base: `feat/full-ui-polish` @ `7385bb5`
Wave: 4

## Scope

Owned files only.

- `app/src/main/java/com/miku/ray/ui/main/RoutingModeView.kt`
- `mikuray-ui/src/main/res/layout-land/activity_main.xml`
- `app/src/main/java/com/miku/ray/ui/main/GroupServerFragment.kt`
- `app/src/test/java/com/mikubox/mihomo/RoutingModeAndHomeLayoutTest.kt`
- `.scratch/full-ui-polish/issues/11-mode-mask-and-landscape-dock.md`

## Requirements

1. Mid-slide `RoutingModeView` keeps uncovered labels in crisp `colorOnSurface` and draws a visual-only covered row in `colorOnPrimary`, clipped to the sliding pill.
2. Landscape home stacks `layout_bottom_overlay` below the pager so profile cards are not covered, and keeps `fab` inside `blur_bottom_status`.
3. Docked landscape list padding stays a small breathing gap; portrait floating clearance stays `statusCard.height + bottomMargin + gap`.

## Verification

### Red

Command:

```
./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.RoutingModeAndHomeLayoutTest"
```

Production code still at `7385bb5`. 8 tests, 3 failures:

- `routingModeMidSlideKeepsUncoveredLabelsCrispAndClipsCoveredRowToPill`: `Uncovered Rule label must stay crisp colorOnSurface, not blended grey; actual=#FF8E8D8F expected:<-14869728> but was:<-7434865>`
- `landscapeDockKeepsPagerAboveBottomBarAndFabInsideStatusCard`: `2400x1080 view_pager parent bottom must stay at or above layout_bottom_overlay top; parentBottom=1080 overlayTop=903`
- `groupServerDockedLandscapePadsWithoutRoutingModeDeadSpace`: `Docked landscape overlay must sit below view_pager, pagerBottom=1078 overlayTop=901`

The other 5 existing tests still passed on the base code.

### Green

- `./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.RoutingModeAndHomeLayoutTest"` passed 8/8. XML: `tests="8" failures="0" errors="0"`.
- `./gradlew :app:lintDebug` finished with 0 errors and 271 warnings.
- `git diff --check` was clean.
- Emulator was not run.
- Implementation commit: `b65cb08cf6d913ca928b745ce0cc45cd5c75103c`.

## Comments

Resolved with a pill-clipped covered label row, a docked landscape bottom bar, and dock-aware list padding.
