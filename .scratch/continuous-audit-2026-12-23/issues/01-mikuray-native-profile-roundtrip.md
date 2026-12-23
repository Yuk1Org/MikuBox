# 01: Make .mikuray export/import round-trip through the native profile store

Type: task
Status: resolved
Blocked by: none

## What to build

`.mikuray` import currently writes only the legacy MMKV mirror, so the next
`MikuRayProfileSync.sync()` treats the imported entry as stale and removes it.
Export also reads the mirror and can lose the full YAML for single-node profiles.

Route `.mikuray` profile export and import through `MihomoProfileStore` / the
`MikuProfiles` seam, preserving the complete configuration, group placement, and
legacy payload compatibility.

## Acceptance criteria

- [x] Importing a `.mikuray` payload creates entries in `MihomoProfileStore` that survive `MikuRayProfileSync.sync()`.
- [x] Exporting a single-node profile preserves its full configuration across export → import.
- [x] Group exports/imports preserve group membership and use a real profile group.
- [x] Existing encrypted `.mikuray` file encrypt/decrypt behavior stays intact.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests com.mikubox.mihomo.MikuRayNativeProfileRoundTripTest --no-daemon --console=plain` → 4 tests completed, 4 failed (`/tmp/ticket01-red.log`).
- GREEN: `./gradlew :app:testDebugUnitTest --tests com.mikubox.mihomo.MikuRayNativeProfileRoundTripTest --no-daemon --console=plain` → BUILD SUCCESSFUL; focused review run also passed 6 tests.
- Implementation: `.mikuray` export/import now routes through `MikuProfiles.impl` (`MihomoProfileStore`), preserves raw YAML and group membership, rolls back failed group imports, and supports legacy Hysteria1/Hysteria2 share-link conversion.
- Verified in full `:app:testDebugUnitTest` (18 suites, 178 tests, 0 failures).
