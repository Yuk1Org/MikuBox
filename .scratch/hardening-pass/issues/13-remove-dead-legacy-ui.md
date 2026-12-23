# 13: Remove unreferenced legacy UI classes

Type: task
Status: claimed
Blocked by: none

## What to build

Remove the 8 verified-dead legacy UI classes that have zero external callers across Kotlin, Java, XML, or manifest files:

- `RoutingMenuBottomSheet.kt`
- `ShareSubBottomSheet.kt`
- `SubGroupOptionsBottomSheet.kt`
- `RoutingSettingRecyclerAdapter.kt`
- `RoutingSettingsViewModel.kt`
- `SubSettingRecyclerAdapter.kt`
- `SubscriptionsViewModel.kt`
- `QSTileService.kt` (superseded by `MikuTileService`)

Double-check via repo-wide search before deleting each file that nothing in `app/`, `mikuray-ui/`, `remixicon/`, or tests references it. Do NOT remove any layout/string resources unless confirmed unused everywhere (keep deletion surgical and safe).

## Acceptance criteria

- [ ] All 8 dead classes are removed cleanly with zero dangling references.
- [ ] `:app:testDebugUnitTest`, `:app:lintDebug`, and `python3 tools/locale-coverage.py --ci` stay green.

## Comments
