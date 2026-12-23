# 09: Fix pinned auto-group selection and URL-asset file deletion

Type: task
Status: resolved
Blocked by: none

## What to build

- A pinned automatic strategy group renders both the `Automatic` row and the
  pinned member as selected, because the adapter marks `member.automatic` true
  unconditionally.
- Deleting a URL-defined user asset from `UserAssetUrlActivity` removes only its
  MMKV entry and leaves the downloaded file in `filesDir/mihomo`.

## Acceptance criteria

- [x] A pinned automatic group has exactly one selected row (the pinned member); an unpinned automatic group selects only `Automatic`.
- [x] Deleting a URL asset from the edit page removes its safe canonical file under `filesDir/mihomo` as well as its MMKV entry.
- [x] Unsafe/colliding asset names remain protected from deletion.

## Answer

- RED: `ProfileCleanupAndGroupsTest` pinned automatic selection failed with `expected:<[Fast]> but was:<[Automatic, Fast]>`; `GeoAssetsTest` URL-asset deletion left metadata behind (`/tmp/tickets-08-09-red.log`).
- GREEN: focused run → all related tests passed; full `:app:testDebugUnitTest` → 178 tests, 0 failures.
- Implementation: `ProxyMemberAdapter` selects the automatic row only when no member is pinned, otherwise only the pinned member; `UserAssetUrlActivity.deleteServer()` deletes the safe canonical file under `filesDir/mihomo` before removing metadata while keeping unsafe/reserved names protected.
