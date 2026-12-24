# 64: Match built-in geo asset names case-insensitively in UserAssetViewModel.buildAssetList

Type: task
Status: resolved
Blocked by: none

## What to build

`UserAssetViewModel.isBuiltInGeoAssetName()` compares names case-insensitively,
but `buildAssetList()` uses case-sensitive `==` when checking whether
built-in geo assets (`geosite.dat`, `geoip.dat`, `geoip-only-cn-private.dat`,
`geoip.metadb`) are already present in saved assets and when pinning
`GEOIP_ONLY_CN_PRIVATE_URL`.

A saved asset with different casing (e.g. `GeoIP-Only-CN-Private.dat` or
`GeoSite.dat`) causes duplicate built-in entries in the asset list and keeps
an arbitrary non-canonical URL on the locked `geoip-only-cn-private.dat` entry.

Use `equals(..., ignoreCase = true)` in `buildAssetList()` so it agrees with
`isBuiltInGeoAssetName()`.

## Acceptance criteria

- [x] Saved assets named `GeoIP-Only-CN-Private.dat`, `GeoSite.dat`, `GeoIP.dat`, or `GeoIP.metadb` do not duplicate built-in rows.
- [x] A mixed-case `GeoIP-Only-CN-Private.dat` entry still pins `AppConfig.GEOIP_ONLY_CN_PRIVATE_URL` and stays locked.
- [x] `GeoAssetsTest` passes.

## Answer

- RED: `GeoAssetsTest.mixedCaseBuiltInGeoAssetsDoNotDuplicateAndPinOfficialUrl`
  produced 7 rows instead of 4 (`[geosite.dat, geoip.dat, geoip-only-cn-private.dat, geoip.metadb, GeoIP-Only-CN-Private.dat, GeoSite.dat, GeoIP.metadb]`).
- GREEN: Updated `UserAssetViewModel.buildAssetList()` to match built-in names
  with `trim().equals(..., ignoreCase = true)`, agreeing with
  `isBuiltInGeoAssetName()`. `GeoAssetsTest` passed.
