# Ticket 03: Exit-IP Probe Hygiene, Direct Proxy Isolation & Clean Retry Lifecycle

Type: bug
Status: resolved
Resolution: Integrated as `6b45f03` (from child commit `47c4940c`). `CoreServiceManager.measureIp()` wired to `SpeedtestManager.getRemoteIPInfoOutcome()` in the follow-up integration commit.
Owner: Orca worker `fix-exit-ip-probe`

## Evidence (`MikuBox_logcat_2026-12-24_21-08-50.txt`)
1. After `[Stop] done` (`21:08:45.482`):
   - `21:08:45.904 W/...: Failed to get URL content: https://api.ipify.org?format=json (ConnectException: Failed to connect to /127.0.0.1:10808)`
   - `21:08:45.907 W/...: Failed to get URL content: https://api.ip.sb/geoip (ConnectException: Failed to connect to /127.0.0.1:10808)`
   - `21:08:45.908 W/...: exit-IP probe failed (path=device network, tunnel=down): api.ipify.org=no content; api.ip.sb=no content`
2. Opaque failure diagnostics:
   - `21:07:53.856` logs `InterruptedIOException: timeout` for `api.ip.sb` and `api.ipify.org`, yet `21:07:53.859` logs `api.ip.sb=no content; api.ipify.org=no content`, dropping the actual cause.
3. Repeated probe retries/storm while failing (`21:08:18`–`21:08:29`):
   - `MainViewModel.doFetchCurrentIp()` retries every few seconds even while `ExitIpSnapshot` is in its 15–30s backoff window, producing repeated empty failures.

## Root Cause
- `SpeedtestManager.kt`:
  - `fetchProbeContent()` (`lines 200-232`): when `httpPort == 0` (`direct = true`), it does NOT call `builder.proxy(Proxy.NO_PROXY)`. OkHttp therefore inherits the default/system `ProxySelector` (which can still point to `127.0.0.1:10808` right after VPN teardown or when `appendHttpProxy` is active!), causing a `device network` probe to hit the dead local inbound!
  - `fetchProbeContent()` returns only `String?`, so `raceExitIpProbes()` loses whether failure was a timeout, `ConnectException`, HTTP 5xx, etc., and always logs `"no content"`.
- `ExitIpSnapshot.kt`:
  - `get()` returns plain `String?` for both "fetched and failed" and "skipped due to backoff", and shares `lastFailureDetail` globally on `SpeedtestManager` across concurrent `direct=true` and `direct=false` calls (contributing to misleading failure attribution!).
- `MainViewModel.kt`:
  - Inspect `doFetchCurrentIp()`, `ipRetryJob` (around lines 490-570), and `isRunning` transitions (`MSG_STATE_STOP_SUCCESS`, `MSG_STATE_START_SUCCESS`, `onCleared()`): cancel any pending `ipRetryJob` and `directIpJob` cleanly when transitioning between running/stopped states, and avoid spamming `MSG_MEASURE_IP` while a probe round is suppressed/in-flight.

## What to fix (root cause only)
1. `app/src/main/java/com/miku/ray/handler/SpeedtestManager.kt`:
   - In `fetchProbeContent()`, when `httpPort == 0`, explicitly set `builder.proxy(Proxy.NO_PROXY)` (preserving existing proxy + auth logic when `httpPort != 0`).
   - Add a lightweight `ProbeFetchResult(val body: String?, val failureReason: String? = null)` (keeping `suspend fun fetchProbeContent(...)` returning `String?` compatible for any existing tests/callers, e.g. via `fetchProbeResult(...)` helper!).
   - In `fetchRemoteIPInfo()`, pass `fetchProbeResult(...)` into `raceExitIpProbes()` (or add a clean overload/optional reason callback while keeping the existing `raceExitIpProbes` signature used by tests intact!) so `probeRoundFailureLine()` logs exact reasons (`timeout`, `ConnectException`, `HTTP 502`, `no content`, `unparseable answer`, etc.) instead of always `"no content"`.
   - Do not let a `direct = true` round overwrite `lastFailureDetail` belonging to a `direct = false` tunnel round (`if (!direct) lastFailureDetail = ...`).
   - Keep `fetchRemoteIPInfo(direct = false)` checking `MikuCoreBridge.isRunning()` or returning cleanly when stopped so a queued probe doesn't hit `127.0.0.1:10808` once the tunnel has stopped.
2. `app/src/main/java/com/miku/ray/handler/ExitIpSnapshot.kt`:
   - Keep `suspend fun get(fetch: suspend () -> String?): String?` source-compatible for all callers, and add `sealed interface Outcome` (`Value(val text: String)`, `Failed`, `SuppressedByBackoff`) + `suspend fun getOutcome(fetch: suspend () -> String?): Outcome` so callers can tell an actual failure apart from backoff suppression (coordinator can adopt `getOutcome` in `CoreServiceManager.kt` during integration).
   - Ensure `isBackoffActive()` (or `remainingBackoffMs()`) is exposed cleanly so `MainViewModel` won't fire futile retry loops during backoff.
3. `app/src/main/java/com/miku/ray/ui/main/MainViewModel.kt`:
   - Cancel `directIpJob` and pending IP retry jobs whenever tunnel state transitions (`running = true` cancels `directIpJob`; `running = false` cancels pending tunnel retries; `onCleared()` cancels both).
   - Respect `ExitIpSnapshot.remainingBackoffMs()` when scheduling retries so `MainViewModel` doesn't hammer `CoreServiceManager.measureIp()` during the 15–30s backoff window.

## Strict file ownership
- `app/src/main/java/com/miku/ray/handler/SpeedtestManager.kt`
- `app/src/main/java/com/miku/ray/handler/ExitIpSnapshot.kt`
- `app/src/main/java/com/miku/ray/ui/main/MainViewModel.kt`
- NEW test file: `app/src/test/java/com/mikubox/mihomo/ExitIpProbeLifecycleTest.kt` (unique `instrumentedPackages`!)
- Do NOT touch `core/mihomo-bridge/`, `MikuVpnService.kt`, `TrafficController.kt`, or `CoreServiceManager.kt`.

## Verification & commit
- Write RED→GREEN vertical tests in `ExitIpProbeLifecycleTest.kt` covering:
  - `SpeedtestManager.fetchProbeContent(..., httpPort = 0)` uses `Proxy.NO_PROXY` even when `ProxySelector.getDefault()` points at a dead `127.0.0.1:<port>` listener (verified with real local `ServerSocket` / OkHttp interceptor).
  - `probeRoundFailureLine` preserves actual failure causes (`timeout`, `HTTP 502`, `ConnectException`) instead of opaque `"no content"`.
  - `direct = true` failure does not clobber tunnel `lastFailureDetail`.
  - `ExitIpSnapshot.getOutcome()` distinguishes `Value`, `Failed`, and `SuppressedByBackoff`.
  - `MainViewModel` cancels `directIpJob` on tunnel start and stops retry spam during `ExitIpSnapshot` backoff.
- Run `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.ExitIpProbeLifecycleTest" --tests "com.mikubox.mihomo.UiFeedbackAndWeatherTest" --tests "com.mikubox.mihomo.HttpUtilSecurityTest" --console=plain`.
- Commit on your child branch as `Yuk1Org <admin@yuk1.org>` (verify `git var GIT_AUTHOR_IDENT` and `git var GIT_COMMITTER_IDENT`, no personal names/emails/trailers). Do NOT push or tag.

## Deliverable
Report back with `worker_done`: child worktree path, branch, commit hash, exact test results, and summary of each fix.

Placement: this machine (local), the user requested Orca orchestration for analyzing the logcat and fixing lifecycle bugs with SDD/TDD.