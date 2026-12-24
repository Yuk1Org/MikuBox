# 70: Preserve wss scheme in DialerNativeService.resolveControlWsUrl

Type: bug
Status: resolved
Blocked by: none

## What to build

`DialerNativeService.buildDialerProbeUrl()` maps `https` and `wss` dialer
addresses to `https://` when fetching the control token, but
`resolveControlWsUrl()` unconditionally constructs a plaintext `ws://` URI for
the control WebSocket. That downgrades TLS dialer endpoints (and leaks the
extracted token in plaintext / fails TLS handshakes on port 443).

Select `wss` when `uri.scheme` is `https` or `wss` (case-insensitive) and `ws`
otherwise, matching `buildDialerProbeUrl()`.

## Acceptance criteria

- [x] `https://` and `wss://` dialer addresses probe over `https://` and resolve to `wss://.../websocket?token=...`.
- [x] `http://` and bare `host:port` dialer addresses probe over `http://` and resolve to `ws://.../websocket?token=...`.
- [x] `DialerControlReadTest` passes.

## Answer

- RED: `DialerControlReadTest.resolveControlWsUrlResolvesTokenWithinLimit`
  failed with `expected:<ws[s]://dialer.example:443/...> but was:<ws[]://dialer.example:443/...>`.
- GREEN: Selected `wss` when `uri.scheme` is `https` or `wss` (case-insensitive)
  in `DialerNativeService.resolveControlWsUrl()` and asserted both resolved WS
  URLs and probed HTTP(S) URLs for `https://`, `wss://`, `http://`, and bare
  `host:port`. `DialerControlReadTest` passed.
