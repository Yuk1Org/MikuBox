# 67: Preserve added servers and drop removed GUIDs in MmkvManager.restoreOriginServerList

Type: task
Status: resolved
Blocked by: none

## What to build

`MmkvManager.restoreOriginServerList()` overwrites the current group server
list with the previously saved `ORIGIN_` snapshot wholesale. If servers were
added (or a subscription refresh replaced the group) while sorted, switching
back to default order via `MainViewModel.reloadServerList()` silently drops
newly added servers and resurrects stale/deleted GUIDs.

Merge `origin` with the current group list instead: keep only GUIDs still
present in `current` (in their saved `origin` order, deduplicated), then
append any newly added GUIDs from `current` that were not yet in `origin`.

## Acceptance criteria

- [x] Adding a new server after `saveOriginServerList()` and then calling `restoreOriginServerList()` keeps the new server while restoring the original order of existing servers.
- [x] GUIDs removed from the current group list are never resurrected by `restoreOriginServerList()`.
- [x] Re-loading via `MainViewModel.reloadServerList()` with default order (`0`) applies the merged list and clears the `ORIGIN_` key.
- [x] `OriginServerListRestoreTest` passes.

## Answer

- RED: `OriginServerListRestoreTest.reloadWithDefaultOrderRestoresExistingOrderPreservesAddedAndDropsDeleted`
  through `MainViewModel.reloadServerList()` returned `[A, B]` instead of
  `[A, C]` (resurrecting deleted `B` and dropping newly added `C`).
- GREEN: Updated `MmkvManager.restoreOriginServerList()` to keep only existing
  GUIDs in their original order and append newly added GUIDs from the current
  list. `OriginServerListRestoreTest` verifies both storage and
  `viewModel.serversCache` end up with `[A, D, C]`.
