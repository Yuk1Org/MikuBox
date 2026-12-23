# 07: Do not kill the main process when subscription update finishes

Type: task
Status: resolved
Blocked by: none

## What to build

`SubscriptionUpdateService.onDestroy()` unconditionally calls
`Process.killProcess(Process.myPid())`. The service runs in the main process, so a
normal auto-update kills the UI process and tears down the active VPN tunnel.

## Acceptance criteria

- [x] Service teardown after a successful update cancels only its own work/notifications and never kills the process.
- [x] Cancellation and idle start paths retain `START_NOT_STICKY` and cleanup behavior.
- [x] A Robolectric service lifecycle test covers destroy/stopSelf and confirms the host process survives.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests com.mikubox.mihomo.SubscriptionUpdateLifecycleTest --no-daemon --console=plain` → 2 tests completed, 2 failed (`/tmp/red_07.log`).
- GREEN: focused run → 2 tests passed; full `:app:testDebugUnitTest` → 178 tests, 0 failures.
- Implementation: removed unconditional `Process.killProcess(Process.myPid())` from `SubscriptionUpdateService.onDestroy()`; completed, cancel, and idle paths retain `START_NOT_STICKY` and self-stop cleanup without killing the host process.
