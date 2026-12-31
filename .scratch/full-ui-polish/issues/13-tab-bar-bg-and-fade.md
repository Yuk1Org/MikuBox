# Ticket 13: Tab Strip Background Band & Curved Fading-Edge Artifact

Type: task
Status: resolved
Base: `feat/full-ui-polish` @ `ed207c0`
Wave: 5

## Scope

Owned files:

- `app/src/main/java/com/miku/ray/ui/main/ProxyGroupsActivity.kt`
- `app/src/main/java/com/miku/ray/ui/main/TabStripSupport.kt`
- `mikuray-ui/src/main/res/layout/activity_proxy_groups.xml`
- `mikuray-ui/src/main/res/layout-land/activity_proxy_groups.xml`
- `mikuray-ui/src/main/res/layout/activity_main.xml`
- `mikuray-ui/src/main/res/layout-land/activity_main.xml`
- `mikuray-ui/src/main/res/values/ids.xml`
- `app/src/test/java/com/mikubox/mihomo/ProxyGroupsAndTabStripTest.kt`
- `app/src/test/java/com/mikubox/mihomo/RoutingModeAndHomeLayoutTest.kt`
- `.scratch/full-ui-polish/issues/13-tab-bar-bg-and-fade.md`

## Requirements

1. Proxy-group `AppBarLayout` chrome stays `?attr/colorBg` with no lift, so the tab card is not sitting on a contrasting full-width band in light, dark, or AMOLED.
2. `groups_note` keeps a small gap under the tab card.
3. Tab strips stop using Android horizontal fading edges, which drew a curved hairline inside the rounded card clip.
4. Shared `TabStripSupport` overlays straight `colorCard` gradient fades only on edges that can still scroll.

## Comments

Claimed for the tab-strip band and fade-artifact fix.

## Answer

The proxy root, app bar and lifted fill resolve to `colorBg`. Both orientations use zero elevation and disable lift. The activity clears the state animator after Material inflation. The note adds 4dp above the text and 8dp below it.

The original gradient overlays still shared the inner card's rounded clip with the tab content. At the antialiased outline, applying fractional coverage to both draws exposed a one-pixel arc. Drawing the overlays on the outer card after the clipped content fixed it. A 28dp linear gradient runs from `colorCard` to transparent on each scrollable side. The overlay height follows the measured strip because a match-parent child stretched the wrap-content home card over the list.

### Regression checks

- On APK `ef4e8fe9` the right badge cap in `pg-17` had 62 of 1,020 pixels darker than the gradient permits at x=1010–1024, y=600–667. The maximum red deficit was 58. Two host assertions failed when fades shared the inner clip. The full-height home test also reproduced a 2,223px card where 67px was expected.
- After the fix the same cap had 0 violations. Pixel (1024,626) changed from RGB(179,210,205) to RGB(238,244,241). The home fade and tab both span y=522–626, 105px high. The wrapper ends at y=647 above the first profile at y=677.

### eta34 CheckJNI

API 34, 420dpi, 1080×2400 portrait and 2400×1080 landscape. Launched with `-read-only -no-snapshot -no-snapshot-save`. The installed base and the local debug APK both have SHA-256 `c3a2e961117d00f0c0e6f866af3f927cdecb9ea0431b56ec45ac691656a1b270`. The local evidence directory `ui-polish-t13-mnzsmD` contains the final PNGs, UI dumps, `verify_pixels.py`, `pixels.txt` and `logcat-full.txt`.

| Screen | Above (x=540) | Sides (x=15,1064) | Below (x=540) | RGB at all four points |
| --- | --- | --- | --- | --- |
| pg-01 light | y=555 | y=626 | y=698 | 218,229,225 |
| pg-05 light collapsed | y=298 | y=369 | y=441 | 218,229,225 |
| pg-17 light 150% | y=555 | y=634 | y=713 | 218,229,225 |
| pg-12 live dark, expanded / collapsed | y=555 / 298 | y=626 / 369 | y=698 / 441 | 14,21,19 |
| pg-13 live AMOLED, expanded / collapsed | y=555 / 298 | y=626 / 369 | y=698 / 441 | 0,0,0 |

- Background strips above, beside and below the cards had 0/302,222 pixels outside ±1 per channel. The active 73px fades had 0/120,023 pixels outside the linear alpha bounds with ±2 rounding tolerance. The largest channel deviation was 1. The check excludes the outer card silhouette.
- Right fade only on pg-01, pg-05, pg-12, pg-13, pg-17, main-01 and both landscape screens. Both sides faded on pg-03 and pg-03b. Only the left faded on pg-04 and main-04. The single-group strip hid both fades.
- On pg-03b the same label crossed the moving indicator. Its covered sample had 923 white and 0 dark pixels. Its uncovered sample had 2,208 RGB(63,73,71) and 0 white pixels. The first note ink was 43px below the card on pg-01 and 50px on pg-17. On pg-05 the persistent scrollbar at x=1076 spanned y=884–2077 with RGB(143,146,150) in two captures 4.395s apart.
- The app logged `Late-enabling -Xcheck:jni`. Across 14,859 log lines, `FATAL EXCEPTION`, `JNI DETECTED ERROR`, `Fatal signal` and `ANR in` each occurred 0 times. Stopped the service, restored default font and animation scales, night mode off and rotation free. The emulator exited cleanly and adb listed zero devices. Before and after launch the AVD config SHA-256 was `a77c5f5e9cd2ceae7d758298e2c000efe6e6619a7611f7ab837cd6cafd40f0a8`.

### Host gates

- JDK 21. `:app:assembleDebug` passed. `:app:testDebugUnitTest` passed 23/23 with 0 skipped across ProxyGroupsAndTabStripTest (11), RoutingModeAndHomeLayoutTest (8) and TaskerLogcatCheckUpdateTest (4).
- `:app:lintDebug` reported 0 errors and 275 warnings. `python3 tools/locale-coverage.py --ci` passed for 1,322 UI and 44 app keys across all three translations. Both `git diff --check` and `git diff --check e84c17b..HEAD` passed. The `core/mihomo` worktree was clean.
