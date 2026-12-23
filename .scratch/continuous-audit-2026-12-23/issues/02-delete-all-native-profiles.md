# 02: Delete native profiles in the unfiltered delete-all path

Type: task
Status: resolved
Blocked by: none

## What to build

`MainViewModel.removeAllServer()` delegates the unfiltered branch to
`MmkvManager.removeAllServer()`, which only removes MMKV payloads/indexes and
never calls `MikuProfiles.impl.remove()`. The next resume sync mirrors the still
present native profiles back.

## Acceptance criteria

- [x] Unfiltered delete-all removes every non-pinned profile from both `MihomoProfileStore` and the MMKV mirror.
- [x] Pinned profiles remain in both stores.
- [x] A following `MikuRayProfileSync.sync()` does not resurrect deleted profiles.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests com.mikubox.mihomo.NativeProfileLifecycleAuditTest --no-daemon --console=plain` → 5 tests completed, 5 failed, including `unfilteredDeleteAllRemovesNativeProfilesAndKeepsPinnedProfiles` (`/tmp/red_02_03.log`).
- GREEN: focused run → 5 tests passed; full `:app:testDebugUnitTest` → 178 tests, 0 failures.
- Implementation: unfiltered `MmkvManager.removeAllServer()` now removes each non-pinned id from `MikuProfiles.impl` before clearing MMKV payloads; pinned profiles remain and resync does not resurrect removed entries.
