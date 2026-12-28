# Logcat Lifecycle Audit & Root-Cause Fix Map (2026-12-28)

Source log: `MikuBox_logcat_2026-12-24_21-08-50.txt` (MikuBox `0.2.13 (213)`, Android 17 / SDK 37, `arm64-v8a`, OnePlus `PJD110`, PID `6069`).

## Confirmed Root Causes from Primary Log Evidence

1. **Core shutdown leaves live dials, DNS resolvers, `inner` tunnel, proxies/providers & health checks running 7+ s after `[Stop] done`** (`CORE LOG (PREVIOUS)` `13:08:00.496`–`13:08:07.505`):
   - `13:08:00.552` `[Stop] done elapsedMs=56`
   - `13:08:01.599` `[TCP] mihomo --> 1.1.1.1:443 using DNS-Strategy[JP-Trojan]`
   - `13:08:01.600` `[TCP] 127.0.0.1:34070 --> api.ip.sb:443 match Match using Default-Strategy[JP-Trojan]`
   - `13:08:02.251` `because Google-Strategy failed multiple times, activate health check`
   - `13:08:06.683` `[TCP] dial DNS-Strategy mihomo --> 8.8.8.8:443 error: ... connection timed out`
   - `13:08:07.452` `because DNS-Strategy failed multiple times, activate health check`
   - `13:08:07.498` `[TCP] mihomo --> 223.5.5.5:443 using DIRECT`
   - Caused by `shutdownCore()` in `core/mihomo-bridge/main.go:128-158` omitting `tunnel.OnSuspend()`, `inner.New(nil)`, proxy/provider/health-check close, synchronous DNS resolver reset/teardown, and pre+post `statistic.DefaultManager.Range(Close)`.
2. **Core log timestamps are UTC (`13:08:13`) instead of device local offset (`21:08:13 +0800`)** in `core/mihomo-bridge/log_file.go:143`.
3. **Android VPN service teardown publishes disconnected & removes foreground protection before `MihomoStop()` runs, and double-stops `TrafficController`** (`21:07:54.436/.437`, `21:08:00.485/.486`, `21:08:45.373/.374`, `21:08:45.482`):
   - `MikuVpnService.stopVpn()` calls `TrafficController.stop()`, then `stopCore()` calls `TrafficController.stop()` again.
   - `stopCore()` emits `CoreServiceManager.announceTunnelStopped(this)` (`MSG_STATE_STOP_SUCCESS`) and `stopVpn()` calls `stopForegroundCompat()` + `stopSelf()` on the main thread while `CoreServiceRuntime.stop(this)` (`MihomoStop()`) has not even run on `startExecutor` yet.
   - Start #2 also observed `[Core] attachTun ok fd=186 elapsedMs=1004` immediately after Stop #1.
4. **Exit-IP probe storm, `direct` probe hitting `127.0.0.1:10808` after stop, and opaque `"no content"` reasons** (`21:07:53.856`–`863`, `21:08:18.106`–`29.436`, `21:08:45.904`–`908`):
   - 4–8 overlapping `Exit-IP measurement returned nothing` warnings fire per failure round (including empty `requestId=`).
   - At `21:08:45.904` (after `[Stop] done`), OkHttp fails with `ConnectException: Failed to connect to /127.0.0.1:10808` while `21:08:45.908` logs `path=device network, tunnel=down`. `SpeedtestManager.fetchProbeContent()` lacks `.proxy(Proxy.NO_PROXY)` when `httpPort == 0`, and `raceExitIpProbes()` collapses real exceptions/HTTP codes into `"no content"`.
   - `MainViewModel.doFetchCurrentIp()` does not cancel stale retry/direct jobs cleanly across connected ↔ disconnected transitions.

## Note (non-bug environmental observations)

- `103.30.78.42:443` timed out repeatedly during the session before `Default-Strategy`/`Google-Strategy` failed over to `JP-Trojan` at `21:08:38`; this explains the initial 25s connection errors while the first node was unreachable, whereas the 7s post-stop dialing and `127.0.0.1:10808` probe leaks are genuine MikuBox lifecycle bugs.
- `wap.cmpassport.com:443` matched `Match` → `JP-Trojan` (carrier domain outside user's `geosite:cn` list; user config behavior).

## Dispatched Fix Tickets

- [x] [01-core-shutdown](issues/01-core-shutdown-and-tz.md) — `fix-core-shutdown` (`fd63897`, from `0def1464`): complete `shutdownCore()` teardown in `core/mihomo-bridge/main.go` + timezone alignment via `MihomoSetTimezoneOffset` (wired in `mihomo_jni.cpp` + `MihomoCore.kt` in integration commit)
- [x] [02-vpn-lifecycle](issues/02-vpn-service-lifecycle.md) — `fix-vpn-service-lifecycle` (`132ab41`, from `3215489b`): wait for `CoreServiceRuntime.stop()` before `DISCONNECTED` / `announceTunnelStopped` / `stopForegroundCompat` / `stopSelf`, idempotent `TrafficController.stop()`, dedupe/cancel `CoreServiceManager.measureIp()`
- [x] [03-exit-ip-probe](issues/03-exit-ip-probe-hygiene.md) — `fix-exit-ip-probe` (`6b45f03`, from `47c4940c`): explicit `Proxy.NO_PROXY` for direct probes, preserve real failure reasons in `probeRoundFailureLine`, `ExitIpSnapshot.Outcome` + backoff helpers (adopted by `CoreServiceManager.measureIp()` in integration commit), clean `MainViewModel` IP retry/direct cancellation on disconnect

## Integration Verification

- `python3 tools/locale-coverage.py --ci`: `mikuray-ui` 1305 keys, `app` 44 keys, 0 missing / 0 plurals-quantity / 0 placeholder.
- `core/mihomo-bridge`: `go test -v ./...` 19 passed; `-tags with_gvisor,cmfa` 20 passed; `GOOS=android GOARCH=arm64 CGO_ENABLED=1 go build -buildmode=c-shared -tags with_gvisor,cmfa` (`NDK 29.0.13599879`) succeeded.
- `./gradlew :app:testDebugUnitTest :app:testMihomoBridge :app:lintDebug --no-daemon --console=plain`: `BUILD SUCCESSFUL`; 45 XMLs, `tests=331 failures=0 errors=0 skipped=0`; lint `0 errors`, `253 warnings`.
