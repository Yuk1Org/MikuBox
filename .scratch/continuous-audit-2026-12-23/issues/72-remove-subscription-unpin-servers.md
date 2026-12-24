# 72: Unpin deleted group servers via shared helper in MmkvManager

Type: bug
Status: resolved
Blocked by: none

## What to build

`MmkvManager.removeServer()`, `removeServers()`, and `removeServerViaSubid()`
each duplicate server-cleanup logic. `removeServer()` and `removeServers()`
remove deleted GUIDs from `KEY_PINNED_SERVERS`, but `removeServerViaSubid()`
(invoked by `removeSubscription()`) forgets to unpin them, leaving dangling
GUIDs in `KEY_PINNED_SERVERS` forever after a group/subscription is removed.

Extract a single `unpinServers(guids: Collection<String>)` helper and call it
from `removeServer()`, `removeServers()`, and `removeServerViaSubid()` so all
three deletion paths share one source of truth.

## Acceptance criteria

- [x] Removing a subscription/group via `MmkvManager.removeSubscription()` unpins every server GUID that belonged to that group while keeping pinned GUIDs from other groups.
- [x] `removeServer()`, `removeServers()`, and `removeServerViaSubid()` share `unpinServers()`.
- [x] `NativeProfileLifecycleAuditTest` passes.

## Answer

- RED: `NativeProfileLifecycleAuditTest.removingSubscriptionUnpinsDeletedServersWithoutAffectingOtherGroups`
  failed with `AssertionError: Deleted group's server must be unpinned`.
- GREEN: Extracted `MmkvManager.unpinServers(guids: Collection<String>)` and
  called it from `removeServer()`, `removeServers()`, and
  `removeServerViaSubid()`. `NativeProfileLifecycleAuditTest` passed.
