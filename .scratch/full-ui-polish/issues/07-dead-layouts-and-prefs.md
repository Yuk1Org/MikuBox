# Ticket 07: Dead Layouts Cleanup & Preference Category/Row Geometry

Type: task
Status: resolved
Wave: 2

## Scope

Owned files only. Base `feat/full-ui-polish` @ `8a5d7d7`.

- `mikuray-ui/src/main/res/layout/activity_server_group.xml`
- `mikuray-ui/src/main/res/layout/activity_server_proxy_chain.xml`
- `mikuray-ui/src/main/res/layout/item_recycler_proxy_chain_member.xml`
- `app/src/main/java/com/miku/ray/ui/server/ServerProxyChainMemberAdapter.kt`
- `mikuray-ui/src/main/res/layout/uwu_preference_category_basic.xml` and the 16 character variants
- `mikuray-ui/src/main/res/layout/uwu_preference_material.xml`
- `mikuray-ui/src/main/res/layout/uwu_preference_material_switch.xml`
- `app/src/test/java/com/mikubox/mihomo/DeadLayoutsAndPrefsTest.kt`
- `.scratch/full-ui-polish/issues/07-dead-layouts-and-prefs.md`

`uwu_preference_category_gradient.xml` was inspected and left unchanged.

## Caller check

`rg` across the repo, including manifests, tests, and layout `tools:` attributes:

- `activity_server_group.xml` had no remaining references. `ServerGroupActivity` is already absent from the merged manifest.
- `activity_server_proxy_chain.xml` had no remaining references. `ServerProxyChainActivity` is already absent from the merged manifest. Its only `item_recycler_proxy_chain_member` mention was a `tools:listitem` inside that dead layout.
- `ServerProxyChainMemberAdapter` was referenced only by its own source file. `ItemRecyclerProxyChainMemberBinding` was referenced only by that adapter.
- `item_recycler_routing_setting.xml` was already deleted by ticket 04 and was left alone.
- `UwuPreferenceCategory` binds only `R.id.uwu_category_icon`. It never binds `android.R.id.icon` or `icon_frame`.
- The 17 basic/character category layouts included AndroidX `@layout/image_frame`, whose `icon_frame` has `minWidth="56dp"`, and none of them declare `uwu_category_icon`.
- The gradient category layout has `uwu_category_icon` and no `image_frame`, so it was not edited.

Out of scope and left in place: unused `action_server_proxy_chain.xml` and `server_proxy_chain_*` strings. Those files were not owned.

## Changes

- Deleted the three dead layouts and `ServerProxyChainMemberAdapter.kt`.
- Removed the unused `@layout/image_frame` include from `basic` and all 16 character category headers so the weighted title column can use the trailing width.
- Changed the weighted text `RelativeLayout` in `uwu_preference_material.xml` and `uwu_preference_material_switch.xml` from `layout_width="wrap_content"` to `layout_width="0dp"`, keeping `layout_weight="1"`.

## TDD

Red, production code still at `8a5d7d7`:

```
DeadLayoutsAndPrefsTest > categoryHeadersDoNotReserveEmptyIconFrame FAILED
    java.lang.AssertionError: uwu_preference_category_basic.xml must not include unused image_frame
DeadLayoutsAndPrefsTest > deadServerLayoutsAndProxyChainAdapterAreAbsent FAILED
    java.lang.AssertionError: activity_server_group.xml must be removed from the layout dir
DeadLayoutsAndPrefsTest > preferenceTextColumnsUseZeroWidthWeight FAILED
    java.lang.AssertionError: uwu_preference_material weighted text column must use width 0, not wrap_content expected:<0> but was:<-2>
3 tests completed, 3 failed
```

Green:

```
./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.DeadLayoutsAndPrefsTest"
BUILD SUCCESSFUL
DeadLayoutsAndPrefsTest tests=3 failures=0 errors=0
```

Robolectric `Paint.measureText` reported a 72px width for a long 26px title, so the suite asserts the required `width == 0` / `layout_weight == 1` contract and a 320dp / fontScale 1.5 layout pass, not `lineCount`.

## Verification

```
./gradlew :app:lintDebug
BUILD SUCCESSFUL
0 errors, 270 warnings

git diff --check
clean
```

Emulator was not run. `core/mihomo` was not touched.

## Commit

SHA: 679e9c38ec01d6f47bfb3e3d968596a71e1c5040
