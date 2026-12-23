# 07: Harden VPN start/restart guards, proxy authentication, and probe timeouts

Type: task
Status: resolved
Blocked by: 01

## What to build

Eliminate stuck `CONNECTING` states, stale-profile restart crashes, spurious restarts, HTTP 407 failures on authenticated proxies, and hung probe timeouts:

- Guard `MikuRayCoreBridge.restart()` against unknown or deleted profile IDs (matching `start()` behavior: log warning, restore mirror, return `false` without throwing).
- Catch foreground-service and activity launch failures (`ForegroundServiceStartNotAllowedException`, `ActivityNotFoundException`, `SecurityException`) in `VpnRequestActivity` and `VpnController.startNow()`, resetting `ConnectionStatus` back to `DISCONNECTED` instead of crashing or hanging on `CONNECTING`.
- Cancel `pendingRestart` inside `VpnController.disconnect()` so disconnecting and quickly reconnecting cannot trigger a stale extra restart.
- Include `Proxy-Authorization` headers (when `CoreOverrides.proxyCredentials(context)` is configured) in `MikuRayCoreBridge.currentNodeDelay` and `MihomoSubscriptionUpdater.fetch(throughProxy = true)`.
- Ensure `SpeedtestManager.fetchRemoteIPInfo` and `CoreServiceManager.connectionTestResult` return promptly when the race window expires instead of blocking in `coroutineScope` waiting on hung synchronous I/O. Also stop an uninformative `api.ipify.org` response from dropping country/ISP when a geoip endpoint responds inside a short grace window (or prefer geoip metadata).

## Acceptance criteria

- [x] Calling `MikuRayCoreBridge.restart()` when the MMKV selected profile ID no longer exists returns `false` without throwing and restores the mirror.
- [x] Failing `MikuVpnService.start()` / `VpnController.startNow()` / `VpnRequestActivity` resets `ConnectionStatus` to `DISCONNECTED` only when `!MikuVpnService.running` (narrow platform catches, never clobbering an active tunnel).
- [x] `VpnController.disconnect()` cancels any queued `pendingRestart` under `restartLock`, with dequeued-request identity check inside the Runnable.
- [x] `MihomoSubscriptionUpdater.fetch()`, `MikuRayCoreBridge.currentNodeDelay()`, and `SpeedtestManager.fetchProbeContent()` use `OkHttpClient` with UTF-8 `proxyAuthenticator` (supporting colon-in-password and HTTPS `CONNECT` auth) without sending `Proxy-Authorization` to HTTPS origin servers.
- [x] Hanging/drip-feed HTTP endpoints return within the configured probe/connection-test timeout window, and geoip responses are preferred inside the 600ms grace window over bare `api.ipify.org`.

## Comments

- Two-axis review caught `HttpURLConnection` dropping `Proxy-Authorization` on HTTPS `CONNECT`, `Proxy-Authorization` leaking inside TLS tunnels to HTTPS origin servers, `restart()` cancellation race, unconditional `DISCONNECTED` resets, missing `finally` on `latch.countDown()`, and lingering test threads. All resolved in `3c809be`.

## Answer

Merged anonymously into `chore/setup-agent-skills` at `ea2b8d1` (commits `50c2e6d` + `3c809be`, both `Yuk1Org <admin@yuk1.org>`).
Verified green after merge: `./gradlew :app:testDebugUnitTest --console=plain` (`BUILD SUCCESSFUL in 32s`, including `VpnGuardsAndAuthTest` 19/19 with real `SSLServerSocket` HTTPS `CONNECT` test) and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`).
