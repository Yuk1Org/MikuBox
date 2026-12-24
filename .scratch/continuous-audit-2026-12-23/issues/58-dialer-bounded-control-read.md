# 58: Bound DialerNativeService control-token probe reads

Type: task
Status: resolved
Blocked by: none

## What to build

`DialerNativeService.resolveControlWsUrl()` calls
`response.body?.string().orEmpty()` without a size limit. The control-token
probe only expects a tiny reply, so an oversized response from an untrusted or
misbehaving endpoint can exhaust memory.

Reuse `HttpUtil.readBodyUtf8Bounded()` with a 2 MiB limit in
`resolveControlWsUrl()` (the existing `runCatching` turns `IOException` into
`null`).

## Acceptance criteria

- [x] `DialerNativeService.resolveControlWsUrl()` stops reading responses exceeding 2 MiB and returns `null`.
- [x] Normal token replies under 2 MiB continue to resolve the WebSocket URL.
- [x] `DialerControlReadTest` passes.

## Answer

- RED: `DialerControlReadTest.resolveControlWsUrlStopsReadingPastTwoMib` read
  past 2 MiB without stopping.
- GREEN: Updated `DialerNativeService.resolveControlWsUrl()` to read via
  `HttpUtil.readBodyUtf8Bounded(response.body, CONTROL_PROBE_MAX_BYTES)` (2 MiB).
  `DialerControlReadTest` passed.
