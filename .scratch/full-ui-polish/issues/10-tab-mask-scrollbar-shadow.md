# Ticket 10: Tab Pill Clip-Mask, Persistent Proxy Scrollbar & Test Shadow Fix

Type: task
Status: resolved
Base: `feat/full-ui-polish` @ `7385bb5`
Wave: 4

## Scope

Owned files:

- `app/src/main/java/com/miku/ray/ui/main/TabPillMaskLayout.kt`
- `app/src/main/java/com/miku/ray/ui/main/TabStripSupport.kt`
- `mikuray-ui/src/main/res/layout/item_tab_group.xml`
- `mikuray-ui/src/main/res/layout/activity_proxy_groups.xml`
- `mikuray-ui/src/main/res/layout-land/activity_proxy_groups.xml`
- `app/src/test/java/com/mikubox/mihomo/ProxyGroupsAndTabStripTest.kt`
- `.scratch/full-ui-polish/issues/10-tab-mask-scrollbar-shadow.md`

## Requirements

1. Remove `ShadowProxyGroupsMmkv` and reuse `UiFeedbackShadowMmkv` so `ProxyGroupsAndTabStripTest` and `TaskerLogcatCheckUpdateTest` can run in one Gradle fork.
2. Replace flat `ColorUtils.blendARGB` tab tinting with pill-clipped dual-pass rendering. Pixels inside the indicator stay `colorOnPrimary` / inverted badge colors; pixels outside stay `colorOnSurfaceVariant` / normal badge colors.
3. Keep the proxy-group member list scrollbar visible: vertical, non-fading, `insideOverlay`, `3dp`, in both portrait and landscape.

## Verification log

### Red

Baseline combined command, before the shadow change:

```
./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.ProxyGroupsAndTabStripTest" --tests "com.mikubox.mihomo.TaskerLogcatCheckUpdateTest" --no-daemon --console=plain
```

Result: 13 tests completed, 3 failed. All three `TaskerLogcatCheckUpdateTest` failures were:

```
java.lang.ClassCastException: Cannot cast com.mikubox.mihomo.ShadowProxyGroupsMmkv to com.mikubox.mihomo.UiFeedbackShadowMmkv
```

After rewriting the tab test to require `TabPillMaskLayout` and unblended pixels:

```
./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.ProxyGroupsAndTabStripTest" --no-daemon --console=plain
```

Result: `:app:compileDebugUnitTestKotlin` failed with `Unresolved reference 'TabPillMaskLayout'`.

A later selected-tab check also failed while Material left the indicator height at `Rect(..., bottom=-1)`:

```
Fully covered selected tab must rest on colorOnPrimary, actual=#FF49454F
```

`TabStripSupport.indicatorBounds()` now fills a non-positive indicator height from the tab strip height before converting bounds into each `TabPillMaskLayout`.

### Green

- `./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.ProxyGroupsAndTabStripTest" --tests "com.mikubox.mihomo.TaskerLogcatCheckUpdateTest" --tests "com.mikubox.mihomo.RoutingModeAndHomeLayoutTest" --no-daemon --console=plain` passed.
- XML: `ProxyGroupsAndTabStripTest` `tests="9" failures="0" errors="0"`; `TaskerLogcatCheckUpdateTest` `tests="4" failures="0" errors="0"`; `RoutingModeAndHomeLayoutTest` `tests="6" failures="0" errors="0"`.
- `./gradlew :app:lintDebug --no-daemon --console=plain` finished with 0 errors and 274 warnings.
- `git diff --check` was clean.
- Emulator was not run.
- Implementation commit: `0140d99396d1deb4f5f8423a76d0d619b5912a83`.

## Comments

Resolved with `TabPillMaskLayout` dual-pass clipping, shared `UiFeedbackShadowMmkv`, and a persistent 3dp proxy-group scrollbar.
