# 08: Wire Geo Asset management and PREF_GEO_FILES_SOURCES to Mihomo geodata

Type: task
Status: ready-for-agent
Blocked by: 05

## What to build

Eliminate the dead `UserAssetActivity` / `PREF_GEO_FILES_SOURCES` split-brain where downloads go into `app_assets/` (never read by Mihomo) and changing `PREF_GEO_FILES_SOURCES` needlessly bounces the VPN tunnel:

- Expose a navigation entry to `UserAssetActivity` from Core Settings (so the screen is reachable), OR if `UserAssetActivity` targets legacy Xray `.dat` files incompatible with Mihomo's `geoip.metadb`/`geosite.dat`, align the asset directory/files and `CoreOverrides` `geox-url` override cleanly so downloaded files are actually consumed by Mihomo in `filesDir/mihomo/`.
- Ensure `UserAssetViewModel` sanitizes `item.remarks` into safe filenames and deletes `targetTemp` on download failure or failed rename.
- Stop changing `PREF_GEO_FILES_SOURCES` from blindly restarting the VPN unless the configured URL/source actually feeds Mihomo's geodata config.

## Acceptance criteria

- [ ] `UserAssetActivity` is reachable from Core Settings (no unreachable dead page) AND manages geodata files where Mihomo actually reads them (`filesDir/mihomo/`), or clearly maps to Mihomo `geox-url` config emitted into `overridesJson`.
- [ ] `UserAssetViewModel` sanitizes malicious/path-like `remarks` filenames and removes temporary files after failure.
- [ ] Changing `PREF_GEO_FILES_SOURCES` takes real effect on the emitted config / geodata path (never a silent no-op VPN restart).
- [ ] `python3 tools/locale-coverage.py --ci` passes for any added string resources.

## Comments
