# 29: Scope invalid-server removal to profiles in the current view

Type: task
Status: resolved
Blocked by: none

## What to build

`MainViewModel.removeInvalidServer()` handles the unfiltered "all" branch by
calling `MmkvManager.removeInvalidServer("")`. That scans every key in the
affiliation store rather than the current server list, so stale/orphaned
affiliation records with negative delay can be deleted (and their traffic
folded) even though they are not in the list the user is operating on.

Pass the current target GUIDs to the MMKV removal path so unfiltered removal
only deletes invalid entries that are actually present in the current list,
while preserving the existing group and search-filtered behavior.

## Acceptance criteria

- [x] Unfiltered invalid removal deletes only invalid profiles in the current server list and returns the matching count.
- [x] An orphaned affiliation key with negative delay is left untouched by unfiltered invalid removal.
- [x] Group-filtered and keyword-filtered invalid removal continues to target only the visible server cache.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.NativeProfileLifecycleAuditTest.unfilteredInvalidRemovalLeavesOrphanedAffiliationRecordUntouched' --no-daemon --console=plain`
  → `expected:<1> but was:<2>` (`/tmp/ticket-29-red.log`).
- GREEN: same focused test passed (`/tmp/ticket-29-green.log`).
- Implementation: `MainViewModel.removeInvalidServer()` now enumerates the current server list for the unfiltered branch and calls `MmkvManager.removeInvalidServer(guid)` per target; the MMKV helper no longer scans the entire affiliation store for an empty id.
