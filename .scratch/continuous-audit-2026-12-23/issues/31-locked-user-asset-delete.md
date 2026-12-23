# 31: Protect locked built-in geo assets from deletion

Type: task
Status: resolved
Blocked by: none

## What to build

`UserAssetAdapter` hides the edit action for `locked` entries but leaves the
remove action active. `UserAssetActivity.onRemove()` then resolves the asset's
file name and deletes it from `filesDir/mihomo` without checking `locked`, so a
user can remove the built-in `geoip.metadb`/`geosite.dat` files from the asset
screen. Because built-in entries receive a fresh UUID each reload, metadata
removal does not persist and the next reload re-adds a missing entry; the file
deletion is still destructive.

Refuse removal of locked assets in the activity callback and hide/disable the
remove action for them, while preserving deletion for user-added and URL assets.

## Acceptance criteria

- [x] Built-in locked geo assets remain listed and their files remain on disk after a remove attempt.
- [x] User-added URL/file assets can still be removed from the asset list.
- [x] Existing asset URL save/delete protections remain green.

## Answer

Locked entries now hide the remove action in `UserAssetAdapter` and are rejected
defensively in `UserAssetActivity.onRemove()` before confirmation/deletion.

Evidence:

- RED: `GeoAssetsTest.lockedBuiltInAssetCannotBeRemovedFromUserAssetScreen`
  failed because the locked `geosite.dat` was overwritten with bundled bytes
  after the delete callback ran (`/tmp/ticket-31-red4.log`).
- GREEN: same test passed after the guard (`/tmp/ticket-31-green.log`).
- `GeoAssetsTest.userAssetUrlActivityDeleteRemovesSafeDownloadedFileAndMetadata`
  confirms user-added assets remain deletable.
