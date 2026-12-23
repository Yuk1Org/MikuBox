# 08: Wire Geo Asset management and PREF_GEO_FILES_SOURCES to Mihomo geodata

Type: task
Status: resolved
Blocked by: 05

## What to build

Eliminate the dead `UserAssetActivity` / `PREF_GEO_FILES_SOURCES` split-brain where downloads go into `app_assets/` (never read by Mihomo) and changing `PREF_GEO_FILES_SOURCES` needlessly bounces the VPN tunnel:

- Expose a navigation entry to `UserAssetActivity` from Core Settings (so the screen is reachable), OR if `UserAssetActivity` targets legacy Xray `.dat` files incompatible with Mihomo's `geoip.metadb`/`geosite.dat`, align the asset directory/files and `CoreOverrides` `geox-url` override cleanly so downloaded files are actually consumed by Mihomo in `filesDir/mihomo/`.
- Ensure `UserAssetViewModel` sanitizes `item.remarks` into safe filenames and deletes `targetTemp` on download failure or failed rename.
- Stop changing `PREF_GEO_FILES_SOURCES` from blindly restarting the VPN unless the configured URL/source actually feeds Mihomo's geodata config.

## Acceptance criteria

- [x] `UserAssetActivity` is reachable from Core Settings (`pref_navigate_user_asset`) and manages geodata files inside `filesDir/mihomo/` (with `geoip.metadb` exposed and restored atomically by `SettingsManager.initAssets`).
- [x] `UserAssetViewModel`, `UserAssetActivity`, and `UserAssetUrlActivity` reject unsafe/traversal/runtime filenames (`config.yaml`, `cache.db`, `core.log`, `core-stderr.log`, `*.part`), use unique temp files cleaned unconditionally in `finally` without clobbering existing files, and copy off the main thread on `Dispatchers.IO`.
- [x] `PREF_GEO_FILES_SOURCES` emits `geox-url` (`geoip`/`geosite`) into `overridesJson` (restarting only on trimmed value change) and `core/mihomo-bridge/main.go:549` merges `"geox-url"` via `mergeSection` instead of replacing profile `mmdb`/`asn` (Go edit noted as CI-only since `go` is absent locally).
- [x] `python3 tools/locale-coverage.py --ci` passes (`locale coverage OK`).

## Comments

- Two-axis review caught `main.go` replacing `geox-url` wholesale instead of merging, unsanitized `UserAssetUrlActivity` save/delete, runtime filenames unprotected, fixed temp filename/symlink cleanup, and non-atomic `SettingsManager.initAssets`. All resolved in `95f69e4`.

## Answer

Merged anonymously into `chore/setup-agent-skills` at `93a0e8f` (commits `417fc91` + `95f69e4`, both `Yuk1Org <admin@yuk1.org>`).
Verified green after merge: `./gradlew :app:testDebugUnitTest --console=plain` (`BUILD SUCCESSFUL in 18s`, including `GeoAssetsTest` 5/5) and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`). Note: Go merge edit in `core/mihomo-bridge/main.go` requires CI verification because `go` is unavailable locally.
