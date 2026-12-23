# 04: Reset traffic delta at actual core/session boundaries

Type: task
Status: resolved
Blocked by: none

## What to build

`MikuRayCoreBridge.restart()` clears `MihomoTrafficDelta` before the 1200 ms
debounced request reaches the service, while settings-triggered `VpnController.restart()`
never clears it when `restartVpn()` stops and restarts the core. Both paths can
double-count or swallow post-restart bytes.

Move reset ownership to the actual core stop/start boundary and remove the early
bridge reset.

## Acceptance criteria

- [x] A settings-triggered core restart resets the delta baseline before the new session is sampled.
- [x] Traffic reported between a restart request and the actual restart is not replayed/double-counted after the reset.
- [x] Start, stop, manual restart, and settings restart all converge on the same session-boundary reset.
- [x] Pure `MihomoTrafficDelta` red→green coverage proves the old-session baseline does not swallow the first new-session delta.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests com.mikubox.mihomo.TrafficDeltaBoundaryTest --no-daemon --console=plain` → 4 tests completed, 3 failed (`/tmp/red_04b.log`).
- GREEN: focused run → 4 tests passed; full `:app:testDebugUnitTest` → 178 tests, 0 failures.
- Implementation: removed early `MihomoTrafficDelta.reset()` from `MikuRayCoreBridge.restart()` and moved reset to `CoreServiceRuntime` start/stop boundaries; debounced restart requests no longer clear the baseline before the real session boundary.
