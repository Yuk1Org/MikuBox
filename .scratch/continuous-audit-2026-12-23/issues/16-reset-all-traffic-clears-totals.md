# 16: Clear all-time totals when resetting all traffic

Type: task
Status: resolved
Blocked by: none

## What to build

The "Reset all traffic" path resets each profile's traffic and clears the daily
history, but leaves the all-time upload/download counters intact. The traffic
chip and widget therefore continue showing old totals after the user explicitly
cleared all traffic.

Clear both all-time totals and daily history from `MmkvManager.resetAllTraffic()`.

## Acceptance criteria

- [x] Resetting all traffic clears the all-time totals as well as today's history.
- [x] Unrelated preference keys remain untouched.
- [x] Profile and group traffic reset behavior remains unchanged.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.NativeProfileLifecycleAuditTest.resettingAllClearsEveryNativeProfileButPreservesDailyHistoryKeys' --no-daemon --console=plain`
  → `expected:<null> but was:<(1000, 2000)>` (`/tmp/ticket-16-red.log`).
- GREEN: same focused test passed (`/tmp/ticket-16-green.log`).
- Implementation: `MmkvManager.resetAllTraffic()` now clears all-time totals in
  addition to per-profile traffic and daily history.
