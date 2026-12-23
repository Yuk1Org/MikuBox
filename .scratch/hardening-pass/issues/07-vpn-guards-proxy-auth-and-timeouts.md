# 07: Harden VPN start/restart guards, proxy authentication, and probe timeouts

Type: task
Status: ready-for-agent
Blocked by: 01

## What to build

Eliminate stuck `CONNECTING` states, stale-profile restart crashes, spurious restarts, HTTP 407 failures on authenticated proxies, and hung probe timeouts:

- Guard `MikuRayCoreBridge.restart()` against unknown or deleted profile IDs (matching `start()` behavior: log warning, restore mirror, return `false` without throwing).
- Catch foreground-service and activity launch failures (`ForegroundServiceStartNotAllowedException`, `ActivityNotFoundException`, `SecurityException`) in `VpnRequestActivity` and `VpnController.startNow()`, resetting `ConnectionStatus` back to `DISCONNECTED` instead of crashing or hanging on `CONNECTING`.
- Cancel `pendingRestart` inside `VpnController.disconnect()` so disconnecting and quickly reconnecting cannot trigger a stale extra restart.
- Include `Proxy-Authorization` headers (when `CoreOverrides.proxyCredentials(context)` is configured) in `MikuRayCoreBridge.currentNodeDelay` and `MihomoSubscriptionUpdater.fetch(throughProxy = true)`.
- Ensure `SpeedtestManager.fetchRemoteIPInfo` and `CoreServiceManager.connectionTestResult` return promptly when the race window expires instead of blocking in `coroutineScope` waiting on hung synchronous I/O. Also stop an uninformative `api.ipify.org` response from dropping country/ISP when a geoip endpoint responds inside a short grace window (or prefer geoip metadata).

## Acceptance criteria

- [ ] Calling `MikuRayCoreBridge.restart()` when the MMKV selected profile ID no longer exists returns `false` without throwing.
- [ ] Failing `MikuVpnService.start()` / `VpnController.startNow()` leaves `ConnectionStatus` at `DISCONNECTED` (never stuck on `CONNECTING`).
- [ ] `VpnController.disconnect()` cancels any queued `pendingRestart` so a subsequent connect isn't bounced.
- [ ] Local HTTP proxy requiring Basic `Proxy-Authorization` returns 200 (not 407) for proxied subscription updates and `currentNodeDelay` checks when credentials are configured.
- [ ] A hanging HTTP endpoint does not hold `SpeedtestManager.getRemoteIPInfo` / connection test beyond the configured timeout window.

## Comments
