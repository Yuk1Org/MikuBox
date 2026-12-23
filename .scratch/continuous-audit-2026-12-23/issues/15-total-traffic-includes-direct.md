# 15: Include direct traffic in total usage counters

Type: task
Status: resolved
Blocked by: none

## What to build

`TrafficController.tick()` reports live speed from proxy plus direct bytes, and
the notification session total also sums both. The persisted daily and all-time
usage counters, however, return early when proxy bytes are zero and pass only
proxy bytes to `MmkvManager`, so a DIRECT-only session or the direct portion of
a mixed session is omitted from the traffic chip, widget, and history.

Accumulate proxy and direct bytes for the "Total traffic usage" counters while
keeping per-profile proxy accounting limited to proxy bytes.

## Acceptance criteria

- [x] A DIRECT-only traffic tick updates today's and all-time traffic totals.
- [x] Existing proxy aggregation, profile traffic, speed, and notification behavior remain unchanged.
- [x] A deterministic tick seam exercises the production accumulation path.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.TrafficAndAlertsTest.trafficTickCountsDirectBytesInDailyAndAllTimeUsage' --no-daemon --console=plain`
  → expected `(1000, 2500)` but was `(0, 0)` (`/tmp/ticket-15-red.log`).
- GREEN: same focused test passed (`/tmp/ticket-15-green.log`).
- Implementation: `TrafficController` extracts `applyTick()` and adds a deterministic
  `tickForTest()` seam; total daily/all-time accumulation now uses
  `proxyUplink + directUplink` and `proxyDownlink + directDownlink`, while profile
  accounting continues to use proxy bytes only.
