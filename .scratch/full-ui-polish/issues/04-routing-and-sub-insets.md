# Ticket 04: Routing Settings M3 Upgrade & Subscription Insets

Type: task
Status: resolved
Wave: 1

## Scope
Owned files:
- `app/src/main/java/com/miku/ray/ui/routing/RoutingSettingActivity.kt`
- `mikuray-ui/src/main/res/layout/activity_routing_setting.xml`
- `mikuray-ui/src/main/res/layout/item_recycler_routing_setting.xml`
- `mikuray-ui/src/main/res/layout/activity_sub_setting.xml`
- `mikuray-ui/src/main/res/layout/activity_sub_edit.xml`
- `app/src/main/java/com/miku/ray/ui/subscription/SubSettingActivity.kt`
- `app/src/main/java/com/miku/ray/ui/subscription/SubEditActivity.kt`
- `app/src/test/java/com/mikubox/mihomo/RoutingAndSubInsetsTest.kt`
- `.scratch/full-ui-polish/issues/04-routing-and-sub-insets.md`

## Requirements
1. Replace the programmatic routing screen with the M3 collapsing-toolbar layout, carded profile switches, and bottom edge-to-edge insets, without changing routing enable/disable, plurals, parse-failure, or reconnect behavior.
2. Apply bottom navigation insets to the subscription list `RecyclerView`.
3. Apply bottom navigation and IME insets to the subscription editor scroll view.
4. Delete `item_recycler_routing_setting.xml` only after confirming it has no remaining references.

## TDD Slices
1. `RoutingSettingActivity` inflates `collapsing_toolbar`, insets the scroll view, cards profile rules, and keeps file/policy switch toggles.
2. `SubSettingActivity` grows `RecyclerView` `paddingBottom` by at least 48px after a 48px navigation-bar inset.
3. `SubEditActivity` grows scroll `paddingBottom` to at least 300px after a 48px navigation inset and a 300px IME inset.

## Comments

- `SubSettingActivity` and `SubEditActivity` live under `app/src/main/java/com/miku/ray/ui/subscription/`.
- `item_recycler_routing_setting.xml` had no remaining references after the routing layout stopped using the dead RecyclerView, so it was deleted.
- `applyEdgeToEdgeListInsets()` already pads `max(systemBars.bottom, displayCutout.bottom, ime.bottom)`, so the subscription editor uses that helper. The subscription list XML bottom padding was `16dp`; the helper replaces bottom padding, so that static inset was cleared to `0dp` and the helper now owns the navigation-bar padding.
- Routing settings now inflate `activity_routing_setting.xml`: collapsing toolbar, description, filled apply button, and one `MaterialCardView` per profile. File/policy switch persistence, plurals, parse-failure text, and the `isRunning() || isConnecting()` apply path are unchanged.

## Verification

Red, `@Config(sdk = [31])`, production code still at `e84c17b`:

```
RoutingAndSubInsetsTest > routingSettingUsesCollapsingToolbarCardsInsetsAndSwitchToggles FAILED
    java.lang.AssertionError: Routing settings must inflate the M3 collapsing toolbar
RoutingAndSubInsetsTest > subSettingRecyclerGainsNavigationBarBottomInset FAILED
    java.lang.AssertionError: Subscription RecyclerView paddingBottom must grow by at least 48px, was 16 from 16
RoutingAndSubInsetsTest > subEditScrollClearsNavigationBarAndImeInsets FAILED
    java.lang.AssertionError: Subscription editor paddingBottom must clear the 300px keyboard, was 0
3 tests completed, 3 failed
```

Green:

```
./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.RoutingAndSubInsetsTest' --tests 'com.mikubox.mihomo.*Sub*' --tests 'com.mikubox.mihomo.*Routing*' --tests 'com.mikubox.mihomo.UiFeedbackAndWeatherTest' --no-daemon --console=plain
```

- `RoutingAndSubInsetsTest` tests=3 failures=0 errors=0
- `SchemesAndSubRefreshTest` tests=9 failures=0
- `SubscriptionDecoderTest` tests=20 failures=0
- `SubscriptionMainThreadIoTest` tests=11 failures=0
- `SubscriptionProxyNamesTest` tests=1 failures=0
- `SubscriptionUpdateLifecycleTest` tests=2 failures=0
- `UiFeedbackAndWeatherTest` tests=21 failures=0
- `./gradlew :app:lintDebug` BUILD SUCCESSFUL, lint errors=0
- `git diff --check` exit 0
- No emulator run.

IME insets need API 30+, so the Robolectric suite runs on sdk 31. An earlier sdk 29 green attempt left the editor padding at 48px because the IME inset was dropped.

Implementation commit: `ff77aa1d6c463cbc3da8c33d3bdc1e57c50c486e`
