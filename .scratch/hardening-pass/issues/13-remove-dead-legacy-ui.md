# 13: Remove unreferenced legacy UI classes

Type: task
Status: resolved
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

- [x] All 8 dead classes are removed cleanly with zero dangling references.
- [x] `:app:testDebugUnitTest`, `:app:lintDebug`, and `python3 tools/locale-coverage.py --ci` stay green.

## Comments
- Two-axis review: Spec and Standards passed with no findings; dead classes confirmed zero references across Kotlin/Java/XML/manifest/tests. Child branch refs renamed to anonymous `ticket-*` names before merge.

## Answer

Merged anonymously into `chore/setup-agent-skills` at `1166046` (commit `575c1da`, `Yuk1Org <admin@yuk1.org>`). Verified green after merge: `./gradlew :app:testDebugUnitTest :app:testMihomoBridge --console=plain` (152/152), `./gradlew :app:lintDebug :app:assembleDebug --console=plain` (`BUILD SUCCESSFUL`), and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`).
