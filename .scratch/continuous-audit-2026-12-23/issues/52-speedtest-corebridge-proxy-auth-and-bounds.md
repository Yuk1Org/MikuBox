# 52: Strip Proxy-Authorization on HTTPS redirects in SpeedtestManager and MikuRayCoreBridge, and bound SpeedtestManager reads

Type: task
Status: resolved
Blocked by: none

## What to build

Ticket 47 fixed `HttpUtil` so `Proxy-Authorization` is never forwarded to HTTPS
origins across `http://` → `https://` redirects. `SpeedtestManager.fetchProbeContent()`
and `MikuRayCoreBridge.currentNodeDelay()` still set preemptive
`Proxy-Authorization` on the initial request builder whenever the initial URL
starts with `http://`, while leaving `followRedirects` enabled. If an `http://`
probe URL redirects to `https://`, OkHttp forwards `Proxy-Authorization` inside
the TLS tunnel to the remote origin server.

In addition, `SpeedtestManager.fetchProbeContent()` reads `res.body?.string()`
without a size limit.

Add `ProxyAuthenticator.httpOnlyPreemptiveInterceptor(basicAuth)` and reuse it
in `HttpUtil`, `SpeedtestManager`, and `MikuRayCoreBridge`; also bound
`SpeedtestManager.fetchProbeContent()` via `HttpUtil.readBodyUtf8Bounded()`.

## Acceptance criteria

- [x] `SpeedtestManager.fetchProbeContent()` sends `Proxy-Authorization` on plain `http://` hops but strips it on `https://` hops after an `http://` → `https://` redirect.
- [x] `MikuRayCoreBridge.currentNodeDelay()` sends `Proxy-Authorization` on plain `http://` hops but strips it on `https://` hops after an `http://` → `https://` redirect.
- [x] `SpeedtestManager.fetchProbeContent()` stops reading responses exceeding 2 MiB and returns `null`.
- [x] `ProxyAuthLeakTest`, `HttpUtilSecurityTest`, and `VpnGuardsAndAuthTest` remain green.

## Answer

- RED: `ProxyAuthLeakTest.speedtestAndCoreBridgeDropProxyAuthorizationOnHttpToHttpsRedirect`
  leaked `Proxy-Authorization` to the HTTPS origin on `[/speedtest, /delay]`,
  and `speedtestFetchProbeContentStopsReadingPastTwoMib` buffered a 2.25 MiB
  response body instead of aborting at 2 MiB.
- GREEN: Added `ProxyAuthenticator.httpOnlyPreemptiveInterceptor()` and reused
  it across `HttpUtil`, `SpeedtestManager`, and `MikuRayCoreBridge`, and
  switched `SpeedtestManager.fetchProbeContent()` to `HttpUtil.readBodyUtf8Bounded()`
  with a 2 MiB cap. `ProxyAuthLeakTest`, `HttpUtilSecurityTest`, and
  `VpnGuardsAndAuthTest` passed.
