# 21: Drop stale delay probes after a same-profile tunnel restart

Type: task
Status: resolved
Blocked by: none

## What to build

`MikuRayProfileSync.refreshRowDetails()` guards its asynchronous delay result by
re-checking `isRunning()` and the selected profile id. If the tunnel restarts on
the same profile, both remain true, so a probe launched in the previous session
can write its old delay onto the restarted profile row.

Capture a monotonic tunnel-session revision before launching the probe and only
write the result if that revision is unchanged when the probe completes.

## Acceptance criteria

- [x] A delay result from a previous session does not overwrite the same profile's row after a stop/start.
- [x] A delay result after a profile selection change still does not overwrite the old row.
- [x] Normal row-delay writes remain unchanged.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.NativeProfileLifecycleAuditTest.staleDelayFromPreviousSessionDoesNotOverwriteRestartedSameProfile' --no-daemon --console=plain`
  → `Delay from the previous session must not overwrite the restarted profile row expected null, but was:<654>` (`/tmp/ticket-21-delay-red.log`).
- GREEN: both stale-delay tests passed (`/tmp/ticket-21-delay-green2.log`).
- Implementation: `MikuCoreBridge` exposes `connectionRevision()` from `ConnectionStatus.revision`; `refreshRowDetails()` captures it before launching the probe and requires it to match before writing the delay.
