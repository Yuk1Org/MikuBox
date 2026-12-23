# 03: Reset canonical traffic storage for profile, group, and all scopes

Type: task
Status: resolved
Blocked by: none

## What to build

The reset menu only clears legacy MMKV affiliation totals. Running Mihomo traffic
lives in `MihomoTrafficStore` (`mihomo_traffic`) and is copied back into MMKV by
`MikuRayProfileSync.refreshRowTraffic()`.

## Acceptance criteria

- [x] Resetting the selected profile clears both MMKV and `MihomoTrafficStore` totals and per-proxy breakdown.
- [x] Group reset clears native traffic for every profile in that group.
- [x] All-groups reset clears native traffic for every native profile while preserving all-time/daily history semantics from the existing MMKV reset.
- [x] Active-profile reset rebuilds its session baseline.

## Answer

- RED: `NativeProfileLifecycleAuditTest` failed selected/group/all/active reset assertions (`/tmp/red_02_03.log`).
- GREEN: focused run → 5 tests passed; full `:app:testDebugUnitTest` → 178 tests, 0 failures.
- Implementation: added `MikuCoreBridge.resetProfileTraffic(List<String>)`, implemented by `MikuRayCoreBridge` via `MihomoTrafficStore.reset`; profile, group, and all-scope reset paths clear canonical traffic before MMKV reset, and active-profile reset rebuilds the session baseline.
