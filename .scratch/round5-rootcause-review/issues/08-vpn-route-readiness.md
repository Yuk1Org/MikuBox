# R5RC-08: Gate VPN Connected Publication on Session Route Readiness

Type: bug
Status: resolved
Owner: Yuk1Org
Base: e3a6d43fd0f9bf83d5c4196df4cffdb5be971af0
Branch: fix/r5rc-vpn-route-readiness

## Problem

After `CoreServiceRuntime.attachTun(fd)` succeeded, `MikuVpnService` immediately set `running = true`, updated `ConnectionStatus.Phase.CONNECTED`, and called `CoreServiceManager.announceTunnelStarted(this)` (`MSG_STATE_START_SUCCESS`) before Android/`netd` finished installing the new VPN session's routes. On `eta34` (Android 14 API 34), an independent UID observer (`org.qa.uipath`) firing immediately when `tv_test_state` switched to `Connected. Tap to test` reproduced connection resets on physical source IP `10.0.2.16` when socket creation led `netd`'s `networkAddRouteParcel` (`fast2`: 18/20, `http`: 26/30).

## Root Cause

- `MikuVpnService.startVpn()` treated TUN descriptor attachment as external-UID network readiness.
- None of the three publication surfaces (`MikuVpnService.running`, `ConnectionStatus.Phase.CONNECTED`, `CoreServiceManager.announceTunnelStarted`) waited for Android's default-network callback to confirm the new session's VPN `Network`, interface, link addresses, and unicast routes.
- Internal delay/exit-IP probes transit the local loopback proxy and cannot prove external-UID route installation.

## Fix

- Added `app/src/main/java/com/mikubox/mihomo/service/VpnRouteReadiness.kt`:
  - `RoutePrefix` and `ExactLinkAddress`: numeric-only (no DNS lookup) IPv4/IPv6 CIDR masking for routes and exact unmasked matching for link addresses.
  - `VpnRouteExpectation.fromTunSpec(spec)`: validates non-empty link addresses and routes from the session's `TunSpec` snapshot, covering default (`0.0.0.0/0` / `::/0`), IPv4-only, `bypassLan="1"` public split CIDRs, `bypassLan="3"` custom routes, and `bypassLan="0"` `tun.route-address` routes.
  - Matches unicast routes (`RouteInfo.getType() == RouteInfo.RTN_UNICAST` on API 33+; non-blank interface and non-unreachable/throw/prohibit/blackhole text check on API 24–32) bound to the network's non-blank interface name, rejecting excluded/unreachable routes, partial routes, missing/blank interface, and wrong link addresses.
  - `VpnRouteReadinessTracker<N>` and `AndroidVpnRouteReadinessHandle`: snapshots pre-existing `TRANSPORT_VPN` networks and registers `ConnectivityManager.registerDefaultNetworkCallback` *before* `establishTun(config)`, ignores pre-existing networks and pre-`beginEstablish()` callbacks, tracks candidate networks per `Network`, clears readiness on `onLost` or route regression before `arm()`, completes strictly once, and unregisters idempotently on every exit path (including concurrent `cancel()` during `register()`). Fails closed if `ConnectivityManager` is unavailable.
- Updated `app/src/main/java/com/mikubox/mihomo/service/MikuVpnService.kt`:
  - Passes the single `TunSpec` snapshot to both `establishTun(config, spec)` and `routeReadinessFactory(spec)`.
  - Keeps `starting = true`, `running = false`, `tunFd = MihomoCore.NO_TUN`, and `ConnectionStatus.Phase.CONNECTING` until route readiness succeeds.
  - Gates `VpnController.markConnectedAndReplayRestart`, `ConnectionStatus.Phase.CONNECTED`, `CoreServiceManager.announceTunnelStarted`, `startedAtMillis`, `TrafficController.start()`, connection sound, notification/row/checkpoint loops, and wake lock together inside `publishConnected(...)`, guarded by `generation`, `starting`, and `!stopping`.
  - Leaves `startupTimeout` (`45_000L`) armed through route readiness and cancels/unregisters the active route waiter in `stopCore()`, `onDestroy()`, failure paths, and superseded starts. Keeping `tunFd == NO_TUN` during the wait prevents spurious disconnect sounds and `MSG_STATE_STOP_SUCCESS` broadcasts while `CoreServiceRuntime.stop(this)` still tears down the attached core and TUN cleanly.
  - Preserves `VpnController.restart()` queuing while `starting == true` and atomic replay via `markConnectedAndReplayRestart`.
- Added `app/src/test/java/com/mikubox/mihomo/VpnRouteReadinessTest.kt` (14 tests) covering route matching/normalization, pre-existing VPN filtering, partial/missing/excluded/non-unicast rejection, `onLost`/regression clearing, fast publication, single-shot completion, Android `LinkProperties`/`RouteInfo` extraction, `ConnectivityManager == null` fail-closed, cancel-before-register leak prevention, `TunSpec` snapshot forwarding (`bypassLan="1"` + IPv6), gated publication + restart replay, stop/revoke/destroy/timeout cancellation, stale-generation callback isolation, and `attachTun` failure cleanup.
- Updated `app/src/test/java/com/mikubox/mihomo/Round5CoreServicesTest.kt` (two existing mocked-`tunnelEstablisher` tests) to install an immediate test `VpnRouteReadinessHandle`.
- Production fixes contain no fixed sleeps, no HTTP retries, and no network-binding workarounds. No Go/Mihomo submodule or `androidTest` files were modified.

## Verification

### Host Gates
- `python3 tools/locale-coverage.py --ci`: passed.
- `./gradlew :app:testDebugUnitTest`: `511` tests, `0` failures, `0` errors, `0` skipped (including `VpnRouteReadinessTest` and `VpnControllerRestartRaceTest`).
- `./gradlew :app:lintDebug`: `0` errors, `257` warnings.
- `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`: succeeded for all three ABIs (`arm64-v8a`, `armeabi-v7a`, `x86_64`) and `androidTest`.
- Built APK SHA-256:
  - `app-arm64-v8a-debug.apk`: `55e4f9440481e6ee0638f275108ee956ab1733db1cd632624aba68772f8b4f94`
  - `app-armeabi-v7a-debug.apk`: `b3acd59c14f65aa0deaf76430df8f2efdc79dfb2fbc55a31a7f1561375e45d42`
  - `app-x86_64-debug.apk`: `7f7a72c873e13cedcd41e3b87cfc856ad1ad99afada4fb54e43003424d229bba`
  - `app-debug-androidTest.apk`: `3795176409ea4c5ff9fe0c0e040dcc2a0bebf2fc7945edbad62530012b3ebdc1` (unchanged from ticket 07).

### Device Verification (`eta34`, Android 14 API 34 `arm64-v8a`, CheckJNI enabled)
- CheckJNI confirmed: `dalvik.vm.checkjni=true`, `debug.checkjni=1`, and `Late-enabling -Xcheck:jni` on actual `com.mikubox.mihomo` PIDs across launch and all 18 smoke runs.
- Local, installed, and post-test SHA-256 matched for both `app-arm64-v8a-debug.apk` and `app-debug-androidTest.apk`.
- Evidence directory name: `r5rc-08-route-readiness-T4cJ3A` (under system temp directory).
- Real-UI immediate external-UID observer (`org.qa.uipath`, no route wait in observer, no retries, no network binding):
  - `fast2` (immediate raw TCP, 30 rounds): `30/30` passed, `0` resets, `0` physical source IPs, `30/30` SHA-256-verified 3-leg echoes (4K/64K/384K), `30/30` TUN DIRECT matched, `30` distinct fixture connections (`0` cross-round reuse), `0` UI-before-`netd` (`+53..+145 ms`), `0` connect-before-`netd` (`+54..+145 ms`).
  - `http` (immediate `HttpURLConnection`, 30 rounds): `30/30` passed, `0` resets, `30/30` SHA-256-verified 3-leg echoes, `30/30` TUN DIRECT matched, `46` distinct fixture connections (`0` cross-round reuse), `0` UI-before-`netd` (`+48..+128 ms`), `0` observer-PID `tagSocket`-before-`netd` (`+50..+130 ms`).
  - `bypass_lan_split` (real UI switched to `Bypass private networks` / `bypassLan="1"`, 5 rounds): `5/5` passed, `0` `0.0.0.0/0` routes in `netd`, all `31` public split CIDRs (`0.0.0.0/5`..`240.0.0.0/4`) installed on `tun0` before UI updated (`0` UI-before-`netd`, `+77..+144 ms`), `5/5` SHA-256-verified 3-leg echoes. As expected for `bypassLan="1"`, RFC1918 fixture destination `10.0.2.2:18081` bypassed the VPN via `10.0.2.16`.
- Hardened ticket 07 smoke suite (18/18 `INSTRUMENTATION_CODE: -1`):
  - `library` 10 consecutive runs: `10/10` passed (`40/40` VPN probe rounds PASS, `40` TUN DIRECT, `40` QA-RELAY).
  - 8 modes (`deep_audit`, `lifecycle`, `profile_features`, `script`, `quick_actions`, `MIXED`, `GVISOR`, `library`): `8/8` passed.
  - Smoke fixture echo verification: `206` verified echo pairs, `0` invalid.
  - All `49/49` VPN probe rounds started after `netd networkAddRouteParcel` (the 4 `net=101`/`wlan0` entries are the intentional pre-VPN `LifecycleSmoke` probes while the slow provider is held).
- Error scan across 31 captured logs: `0` JNI errors, `0` FATAL/native crashes, `0` Go panics, `0` ANRs; `files/mihomo/core-stderr.log` is `0` bytes.
- Cleanup verified: read-only `eta34` emulator and fixture stopped, no leftover devices/PIDs/ports (`5556`, `5557`, `18081`, `18082`, `18083`, `18091`), `eta34.avd/config.ini` SHA-256 unchanged.

## Out of Scope / Residual Boundaries

- Pre-existing TCP connections opened before VPN connect remain on their original physical network (standard Android behavior).
- Historical raw 05 384 KiB read timeout (not reproduced).
- Prior `normal` round 20 single `ECONNREFUSED` on `10.10.14.1` (cause unconfirmed).
- `LogUtil` writes service lifecycle lines to the in-process log buffer rather than logcat; timing verification in this report correlates guest `netd` (`networkAddRouteParcel`), `MikuBox` TUN/core logs, `TrafficStats: tagSocket`, and `UiPath` observer timestamps on the same guest clock.
- Sample covers one Android 14 API 34 emulator; physical devices and other OEM ROMs were not tested in this run.
- API 24–32 non-unicast route detection relies on interface presence and `RouteInfo.toString()` keyword filtering because `RouteInfo.getType()` requires API 33; on-device verification ran on API 34 (`getType()` path).
