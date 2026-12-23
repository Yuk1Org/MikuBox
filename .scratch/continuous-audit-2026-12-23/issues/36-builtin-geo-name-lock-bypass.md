# 36: Preserve locked built-in geo protection for same-name user assets

Type: task
Status: resolved
Blocked by: none

## What to build

`UserAssetViewModel.buildAssetList()` omits a built-in locked geo entry whenever
a saved asset has the same remark. Creating or importing a user asset named
`geosite.dat` or `geoip.dat` therefore replaces the locked row with an unlocked
user row, which can then be edited or removed through the normal asset UI.
That defeats the built-in geo deletion protection from ticket 31.

Reject creating new assets with built-in geo names, and ensure existing legacy
or restored same-name saved entries keep the built-in lock semantics.

## Acceptance criteria

- [x] A saved asset with a built-in geo name appears as a locked entry, not an unlocked replacement.
- [x] Creating a new URL asset with a built-in geo name is rejected.
- [x] Existing built-in geo bytes and the locked-removal test remain intact.
- [x] Normal user-added asset save/rename/delete behavior remains green.

## Answer

- RED: `GeoAssetsTest.sameNameUserAssetCannotBypassLockedBuiltInGeoProtection`
  failed because the same-name saved row was unlocked
  (`/tmp/ticket-36-red1.log`).
- GREEN: the focused asset tests passed after adding
  `UserAssetViewModel.isBuiltInGeoAssetName()`, forcing built-in-name rows to
  `locked = true`, rejecting new built-in-name URL/file imports, and guarding
  `UserAssetUrlActivity` save/delete paths (`/tmp/ticket-36-green1.log`).
