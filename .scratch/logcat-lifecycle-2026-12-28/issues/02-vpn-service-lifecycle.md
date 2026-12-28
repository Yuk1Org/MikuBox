# Ticket 02: VPN Service Teardown Ordering, Idempotent Traffic Stop & Probe Dedup

Type: bug
Status: resolved
Resolution: Integrated as `132ab41` (from child commit `3215489b`). `CoreServiceManager.measureIp()` switched to `SpeedtestManager.getRemoteIPInfoOutcome()` in the follow-up integration commit to suppress backoff warnings.
Owner: Orca worker `fix-vpn-service-lifecycle`

## Evidence (`MikuBox_logcat_2026-12-24_21-08-50.txt`)
1. Every stop logs `TrafficController: stopped` twice in 1ms (`21:07:54.436/.437`, `21:08:00.485/.486`, `21:08:45.373/.374`).
2. `stopVpn()` releases foreground protection and calls `stopSelf()` AND `stopCore()` emits `CoreServiceManager.announceTunnelStopped()` (`MSG_STATE_STOP_SUCCESS`) **before** `CoreServiceRuntime.stop(this)` (`MihomoStop()`) finishes on `startExecutor`:
   - `21:08:45.373` `stop requested` -> `TrafficController: stopped` -> `announceTunnelStopped` + `stopForegroundCompat()` + `stopSelf()`
   - `21:08:45.482` `[Core] stopped elapsedMs=93` (**109ms later!**)
3. Multiple overlapping `Exit-IP measurement returned nothing` warnings fire at once (including empty `requestId=`):
   - `21:07:53.860`–`863` (4 warnings in 3ms!)
   - `21:08:18.108` (4 warnings in <1ms!)
4. Note `21:07:54.523` stop -> `21:07:55.256` start shows `service control attached: MikuVpnService` and `gen=1` fresh each time because `stopSelf()` already ran before teardown completed.

## Root Cause
- `MikuVpnService.kt`:
  - `stopVpn()` calls `TrafficController.stop()` (line 814) AND `stopCore()` calls `TrafficController.stop()` again (line 778).
  - `TrafficController.stop()` logs `"TrafficController: stopped"` unconditionally even when nothing was running.
  - `stopVpn()` calls `stopForegroundCompat()` and `stopSelf()` synchronously right after queuing `CoreServiceRuntime.stop(this)` on `startExecutor`, leaving the native core/TUN/inbound alive after the service says it stopped and after `announceTunnelStopped()` already told the UI `"stopped"`.
  - Check `restartVpn()` carefully! In `restartVpn()`, `stopCore(playDisconnectSound = false)` is immediately followed by `startVpn()`, which increments `generation` and queues `start` on the same `startExecutor` — so `stopSelf()` / `stopForegroundCompat()` MUST ONLY run for `stopVpn()`, NOT `restartVpn()`, and `DISCONNECTED` / `announceTunnelStopped` / `stopForegroundCompat` / `stopSelf` on `stopVpn()` must wait for `CoreServiceRuntime.stop(this)` to complete (and guard with `generation.get() == stopGeneration` so a quick new `startVpn()` on the same service instance isn't torn down!).
  - Wait: also check `onDestroy()`! If Android calls `onDestroy()` directly while `stopping == true`, don't re-enter `stopVpn()`; if `stopping == false`, ensure `stopCore()` still runs and releases `CoreServiceRuntime`.
- `CoreServiceManager.kt`:
  - `measureIp()` launches a new coroutine on `probeScope` every time `MSG_MEASURE_IP` arrives without cancelling superseded in-flight probes (or skipping when `requestId` is empty while a named request is already running — wait: keep empty `requestId` working for `announceTunnelStarted` if no other request is active, and when a newer `measureIp()` arrives, cancel the previous `activeIpJob` cleanly so only the latest request reports!).
  - Never log `"Exit-IP measurement returned nothing"` if `!isRunning()` or `epoch != connectionEpoch.get()` or `sequence != ipSequence.get()` (stale/cancelled probe after stop or superseded request!).
  - Check `measureConnection()` (`announceTunnelStarted` calls `measureConnection(service, "")` AND `MSG_REGISTER_CLIENT` calls `measureConnection(service, requestId)`): cancelling the superseded `activeIpJob` immediately stops the duplicate `""` + UUID storm!

## What to fix (root cause only)
1. `app/src/main/java/com/miku/ray/handler/TrafficController.kt`:
   - Make `stop()` idempotent: capture `val wasActive = job != null || listener != null`; only log `"TrafficController: stopped"` when `wasActive` is true.
2. `app/src/main/java/com/mikubox/mihomo/service/MikuVpnService.kt`:
   - Remove the redundant `TrafficController.stop()` call in `stopVpn()` (keep the one in `stopCore()`).
   - Add an optional `onStopped: (() -> Unit)? = null` callback to `stopCore(playDisconnectSound: Boolean = true, onStopped: (() -> Unit)? = null)` (Wait: check whether `CoreServiceManager.announceTunnelStopped(this)` should run **after** `CoreServiceRuntime.stop(this)` finishes on `startExecutor` in the `checkpointHandler.post` block when `generation.get() == stopGeneration` — YES! Wait: for `restartVpn()`, `startVpn()` immediately increments `generation` before the old `stopCore` post executes, so `restartVpn()` won't emit a spurious `DISCONNECTED` or `announceTunnelStopped` while restarting! And check `hadTunnel` before `tunFd = NO_TUN` so `stopVpn()` on an idle service doesn't send spurious stop broadcasts; Wait — also verify `ConnectionStatus.Phase.DISCONNECTING` -> `DISCONNECTED` and `VpnGuardsAndAuthTest` / existing lifecycle tests!).
   - In `stopVpn()`, pass `onStopped = { stopForegroundCompat(); stopSelf() }` so foreground protection stays up until `MihomoStop()` and `AndroidNetworkBridge.stop()` finish (and check `startVpn()` when `stopping == true` — wait: if a fresh `START_VPN` arrives on the *same* service instance while `stopping == true` before `onStopped` executes, `startVpn()` increments `generation`, clears `stopping = false`, and queues `start` after `stop` on `startExecutor`, so `onStopped` sees `generation.get() != stopGeneration` and does NOT call `stopForegroundCompat()` / `stopSelf()`! Clean!).
   - Wait: verify `MikuVpnService.kt` tests (`VpnGuardsAndAuthTest.kt`!) to make sure none assume `stopSelf()` or `announceTunnelStopped()` happens synchronously before `startExecutor` drains; if any test asserts the buggy premature order, inspect carefully and report/update accurately!
3. `app/src/main/java/com/miku/ray/core/CoreServiceManager.kt`:
   - Track `private var activeIpJob: Job? = null` (or synchronized/atomic ref) inside `CoreServiceManager`:
     - In `measureIp()`, cancel the previous `activeIpJob` before launching the new one.
     - In `announceTunnelStopped()` / `restartProbeRound()`, clear `activeIpJob = null` (and `probeScope.cancel()` cancels it).
     - Guard the `"Exit-IP measurement returned nothing"` warning with `isRunning() && epoch == connectionEpoch.get() && sequence == ipSequence.get()` so stale/stopped/superseded rounds never spam logs.

## Strict file ownership
- `app/src/main/java/com/mikubox/mihomo/service/MikuVpnService.kt`
- `app/src/main/java/com/miku/ray/handler/TrafficController.kt`
- `app/src/main/java/com/miku/ray/core/CoreServiceManager.kt`
- NEW test file: `app/src/test/java/com/mikubox/mihomo/VpnLifecycleShutdownTest.kt` (unique `instrumentedPackages`!)
- Update existing `VpnGuardsAndAuthTest.kt` / `TrafficAndAlertsTest.kt` ONLY if strictly needed by the corrected teardown ordering.
- Do NOT touch `core/mihomo-bridge/`, `SpeedtestManager.kt`, `ExitIpSnapshot.kt`, or `MainViewModel.kt`.

## Verification & commit
- Write RED→GREEN vertical tests in `VpnLifecycleShutdownTest.kt` covering:
  - Calling `TrafficController.stop()` twice logs `"TrafficController: stopped"` only once (and calling while idle logs zero times).
  - `MikuVpnService.stopVpn()` does NOT call `stopSelf()`, `stopForeground`, or `announceTunnelStopped` until `CoreServiceRuntime.stop()` completes on the executor, and DOES run all three once teardown completes.
  - A rapid `startVpn()` superseding an in-flight `stopVpn()` cancels the pending `stopSelf()` / `DISCONNECTED` callback (`generation` mismatch).
  - `CoreServiceManager.measureIp()` cancels superseded requests and does not log `"Exit-IP measurement returned nothing"` for stopped or superseded probes.
- Run `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.VpnLifecycleShutdownTest" --tests "com.mikubox.mihomo.VpnGuardsAndAuthTest" --tests "com.mikubox.mihomo.TrafficAndAlertsTest" --console=plain`.
- Commit on your child branch as `Yuk1Org <admin@yuk1.org>` (verify `git var GIT_AUTHOR_IDENT` and `git var GIT_COMMITTER_IDENT`, no personal names/emails/trailers). Do NOT push or tag.

## Deliverable
Report back with `worker_done`: child worktree path, branch, commit hash, exact test results, and summary of each fix.

Placement: this machine (local), the user requested Orca orchestration for analyzing the logcat and fixing lifecycle bugs with SDD/TDD.