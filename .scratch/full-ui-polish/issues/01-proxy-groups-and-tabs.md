# Ticket 01: Proxy Groups & Sliding Tab Strips

Type: task
Status: resolved
Spec: `.scratch/full-ui-polish/spec.md`
Wave: 1

## Scope
Owned files:
- `app/src/main/java/com/miku/ray/ui/main/TabStripSupport.kt`
- `mikuray-ui/src/main/res/layout/item_tab_group.xml`
- `mikuray-ui/src/main/res/layout/activity_proxy_groups.xml`
- `mikuray-ui/src/main/res/layout-land/activity_proxy_groups.xml`
- `mikuray-ui/src/main/res/layout/item_proxy_member.xml`
- `mikuray-ui/src/main/res/drawable/uwu_tabs_rounded_indicator.xml` (only if needed)
- `mikuray-ui/src/main/res/color/uwu_tab_content_tint.xml` (only if needed)
- `app/src/main/java/com/miku/ray/ui/main/ProxyGroupsActivity.kt`
- `app/src/main/java/com/miku/ray/ui/main/ProxyMemberAdapter.kt`
- `app/src/test/java/com/mikubox/mihomo/ProxyGroupsAndTabStripTest.kt`
- `.scratch/full-ui-polish/issues/01-proxy-groups-and-tabs.md`

## Requirements
1. Mid-slide tab label/badge contrast follows indicator overlap, not instant `state_selected`.
2. Horizontal fading edges, long-label `maxWidth` + ellipsize, selected tab scrolled into view.
3. Tab strip grows with font scale 1.0 / 1.3 / 1.5; keep 28dp / 5dp / 23dp concentric card at 1.0.
4. `renderTabs()` keeps a single `OnTabSelectedListener`.
5. Sort-by-delay puts only positive delays first; `0`, failed `—`, and testing `…` go last.
6. Failure `—` uses theme error color (`colorPingRed` is below 4.5:1 on light cards); testing `…` uses `colorOnSurfaceVariant`; positive ms keeps `colorPing`.
7. Blank `member_type` leaves no 4dp gap.
8. Empty state fills remaining space and centers.
9. Member list shows a vertical scrollbar and normal overscroll.
10. `member_test` touch target is at least 48dp.
11. Landscape layout uses a compact toolbar.

## TDD Slices (Red → Green)
1. Mid-slide overlap tinting.
2. Tab strip geometry at fontScale 1.0 / 1.3 / 1.5.
3. Repeated `renderTabs()` fires one selection callback per switch.
4. Sort-by-delay order.
5. Delay text colors.
6. Blank type chip gap.
7. Empty-state layout.
8. Scrollbar and 48dp probe target.
9. Landscape layout inflation.

## Comments

Resolved with shared `TabStripSupport`, proxy-group layout fixes, and Robolectric coverage.

Runtime cause of `pg-07`: a failed probe stores `-1`, but sort used `probed.takeIf { it >= 0 } ?: delay.takeIf { it >= 0 }`. `US-Fail-Socks` had core delay `0`, so the failed dash sorted as `0` ahead of `6ms`. Sort now keeps only delays `> 0`; `0`, `-1`, and testing `-3` go last.

`colorPingRed` (`#FF0099`) is below 4.5:1 on light cards, so failure dashes use theme `colorError`.

Red proof:
- `midSlideTabTintFollowsIndicatorOverlapInsteadOfInstantSelectedFlip` failed to compile until `TabStripSupport` existed.
- `tabStripGeometrySurvivesLargeFontScalesWithoutClippingOrHardEdges` failed with `fontScale=1.0 tab height 40 must fit label 41 plus padding`.
- `repeatedRenderTabsKeepsASingleSelectionListener` failed with `expected:<1> but was:<4>`.
- `sortByDelayPlacesPositiveLatenciesBeforeFailedUnprobedAndTestingRows` failed with `rows=[US-Fail-Socks, Fast, Mid, Slow, Unknown]`.
- `delayColorsDistinguishFailureTestingAndPositiveLatency` failed with `Failure dash must not use success green`.
- `blankMemberTypeLeavesNoExtraVerticalGap` failed with `wrapperHeight=0 marginTop=4`.
- `emptyStateFillsRemainingSpaceAndCenters` failed with `expected:<0> but was:<-2>`.
- `memberListShowsScrollbarAndProbeTargetIsFortyEightDp` failed with `Member list must show a vertical scrollbar`.
- `landscapeProxyGroupsLayoutInflatesWithCompactToolbarAndRequiredIds` failed with `collapsingHeight=120 actionBar=48` before the landscape layout existed.

Green proof:
- `./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.ProxyGroupsAndTabStripTest" --tests "com.mikubox.mihomo.ProfileCleanupAndGroupsTest"` passed `ProxyGroupsAndTabStripTest` 9/9 and `ProfileCleanupAndGroupsTest` 9/9.
- `./gradlew :app:lintDebug` finished with 0 errors. The existing `NotifyDataSetChanged` warning on `ProxyMemberAdapter` was not introduced by this ticket.
- `git diff --check` was clean.
- Emulator `eta34` was not run; Wave 3 owns device recapture.
- Implementation commit: `0db0fafcbec23c13a658de4d381166c8f4cf8015`.
