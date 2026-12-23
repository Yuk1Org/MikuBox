# 24: Drop stale delay probes after a live routing switch

Type: task
Status: resolved
Blocked by: none

## What to build

Within one VPN session and the same selected profile, a live mode/group/exit
switch changes the node carrying traffic without changing
`ConnectionStatus.revision` or `isRunning()`. A delay probe launched before the
switch can therefore return afterward and write the previous node's latency to
the active profile row.

Track a separate monotonic routing revision, advance it when the live tunnel
adopts a routing change, and require it to remain unchanged before writing an
asynchronous delay result.

## Acceptance criteria

- [x] A delay result started before a live routing revision change does not overwrite the same profile row.
- [x] A delay result for the still-current routing revision writes normally.
- [x] Existing selection-change and tunnel-session delay guards remain green.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.NativeProfileLifecycleAuditTest.staleDelayFromPreviousExitDoesNotOverwriteLiveProfileRow' --no-daemon --console=plain`
  → `Delay from the previous exit must not overwrite the live profile row expected null, but was:<789>` (`/tmp/ticket-24-red2.log`).
- GREEN: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.NativeProfileLifecycleAuditTest' --no-daemon --console=plain`
  → 12 tests passed (`/tmp/ticket-24-green3.log`).
- Implementation: added a separate monotonic `routingRevision` to `MikuCoreBridge` / `MikuRayCoreBridge`; live routing changes advance it before `VpnController.refresh()`, `applyRuntimeSettings()` advances it for other live refreshes, and `MikuRayProfileSync.refreshRowDetails()` captures and re-checks it before writing an asynchronous delay result.
