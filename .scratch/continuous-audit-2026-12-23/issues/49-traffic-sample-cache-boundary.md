# 49: Invalidate MihomoTrafficStore per-proxy sample cache at session boundaries

Type: task
Status: resolved
Blocked by: none

## What to build

`MihomoTrafficStore.proxyTotals()` caches `proxyTrafficProvider()` results in
`sessionByProxy` for 500 ms (`SESSION_SAMPLE_MS`). However, `begin()`,
`finish()`, `reset()`, and `fold()` never invalidate `sessionReadAt` /
`sessionByProxy`.

If the user views proxy totals and within 500 ms switches profiles (`begin()`),
resets traffic (`reset()`), or checkpoints (`fold()`), `proxyTotals()` serves
the previous session's or pre-reset per-proxy counters as if they belonged to
the new baseline (e.g., crediting Profile A's node bytes to Profile B, or
showing stale node bytes right after a reset).

Also initialize `sessionReadAt = -SESSION_SAMPLE_MS` so reads before
`elapsedRealtime() == 500ms` (such as fresh tests) do not silently return an
empty map.

## Acceptance criteria

- [x] Switching profiles via `begin(profileB)` within 500 ms of reading `proxyTotals(profileA)` does not leak Profile A's cached per-proxy bytes onto Profile B.
- [x] Calling `reset(context, profileId)` invalidates the cached per-proxy sample so `proxyTotals()` reflects the post-reset counters immediately.
- [x] `TrafficDeltaBoundaryTest` and existing traffic tests stay green.

## Answer

- RED: `TrafficSampleCacheBoundaryTest.beginInvalidatesCachedProxySampleFromPreviousProfile`
  leaked `{NodeA=Totals(upload=1000, download=2000)}` onto Profile B within the
  500 ms cache window, and `resetInvalidatesCachedProxySampleImmediately`
  returned stale pre-reset bytes `(1000, 2000)` instead of `(50, 60)`.
- GREEN: Added `invalidateSampleCache()` in `MihomoTrafficStore` (initializing
  `sessionReadAt = -SESSION_SAMPLE_MS`) and invoked it in `begin()`, `finish()`,
  `reset()`, and `fold()`. `TrafficSampleCacheBoundaryTest` and
  `TrafficDeltaBoundaryTest` passed.
