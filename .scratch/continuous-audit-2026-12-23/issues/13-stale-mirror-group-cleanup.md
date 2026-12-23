# 13: Remove stale mirror groups during the same profile sync

Type: task
Status: resolved
Blocked by: none

## What to build

`MikuRayProfileSync.sync()` checks whether an old subscription/group is empty
before it removes mirror entries for profiles that no longer exist in the native
store. A restored backup can therefore remove the old group and its profile from
native storage while the stale mirror group survives the restore's only sync.

Remove stale server mirrors before deleting stale group mirrors, and ensure a
single sync removes the old group.

## Acceptance criteria

- [x] Restoring a native backup that omits an existing group removes that group
  from the MikuRay subscription mirror in the same `sync()` call.
- [x] The restored profile remains mirrored and selected.
- [x] Removing a group that still owns a valid native profile keeps the group.
- [x] Existing profile lifecycle tests remain green.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.NativeProfileLifecycleAuditTest.restoringBackupWithoutOldGroupRemovesStaleMirrorGroupInOneSync' --no-daemon --console=plain`
  failed with `Stale group mirror must be removed by the restore's single sync`
  (`/tmp/ticket-13-red.log`).
- GREEN: `NativeProfileLifecycleAuditTest.restoringBackupWithoutOldGroupRemovesStaleMirrorGroupInOneSync` → passed (`/tmp/ticket-13-green.log`).
- Implementation: `MikuRayProfileSync.sync()` now removes stale server mirrors before evaluating whether stale group mirrors are empty.
