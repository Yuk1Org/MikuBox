# Ticket 01: Complete Core Shutdown & Local Timezone Logging

Type: bug
Status: resolved
Resolution: Integrated as `fd63897` (from child commit `0def1464`). `MihomoSetTimezoneOffset` wired via `mihomo_jni.cpp` and `MihomoCore.start()` in the follow-up integration commit.
Owner: Orca worker `fix-core-shutdown`

## Evidence (`MikuBox_logcat_2026-12-24_21-08-50.txt`)
- In `CORE LOG (PREVIOUS)`, after `13:08:00.552 I/MikuBox: [Stop] done elapsedMs=56`, the core kept dialing and triggering health checks for **7+ seconds**:
  - `13:08:01.599 I/MikuBox: [TCP] mihomo --> 1.1.1.1:443 using DNS-Strategy[JP-Trojan]`
  - `13:08:01.600 I/MikuBox: [TCP] 127.0.0.1:34070 --> api.ip.sb:443 match Match using Default-Strategy[JP-Trojan]`
  - `13:08:01.602 I/MikuBox: [TCP] 127.0.0.1:34062 --> api.ipify.org:443 match Match using Default-Strategy[JP-Trojan]`
  - `13:08:02.251 W/MikuBox: because Google-Strategy failed multiple times, activate health check`
  - `13:08:06.683 W/MikuBox: [TCP] dial DNS-Strategy mihomo --> 8.8.8.8:443 error: ... connect: connection timed out`
  - `13:08:07.452 W/MikuBox: because DNS-Strategy failed multiple times, activate health check`
  - `13:08:07.498 I/MikuBox: [TCP] mihomo --> 223.5.5.5:443 using DIRECT`
- `CORE LOG` timestamps show `13:08:13` (UTC) while header/logcat show `21:08:13 +0800` (device local time).

## Root Cause (in `core/mihomo-bridge/`)
- `shutdownCore()` in `core/mihomo-bridge/main.go:128-158`:
  1. Never calls `tunnel.OnSuspend()` before tearing down listeners/trackers, so `isHandle()` keeps allowing queued/in-flight connections and `inner` requests.
  2. Never clears `inner.New(nil)`.
  3. Never closes `tunnel.Providers()` (which own `healthCheck.close()`) or `tunnel.RuleProviders()` (if they implement `Close()`) or outbound proxies / proxy adapters (check `core/mihomo/constant/` and `core/mihomo/adapter/` for `Close()` / `io.Closer` / `ResetConnection()` interfaces before writing code!), and never clears `tunnel.UpdateProxies(nil, nil)` / `tunnel.UpdateRules(nil, nil, nil)`.
  4. Never resets/clears `resolver.DefaultResolver` / `resolver.DefaultHostMapper` / `resolver.DefaultService` / `resolver.ProxyServerHostResolver` / `resolver.DirectHostResolver` (note `resolver.ResetConnection()` spawns async goroutines and skips `r.policy`/`r.proxy`/`r.direct`; check `core/mihomo/dns/resolver.go` and call `r.ResetConnection()` / `ClearCache()` cleanly and synchronously where accessible without modifying `core/mihomo/` submodule!).
  5. Calls `statistic.DefaultManager.Range(Close)` only once at the end; closing tracked connections both right after suspending/closing listeners AND after `executor.Shutdown()` ensures nothing slips through during teardown.
  6. Note `Start #2` saw `[Core] attachTun ok fd=186 elapsedMs=1004` right after Stop #1; check whether `shutdownCore()` also needs `tunnel.NatTable()` reset/close (check exact `C.NatTable` methods in `core/mihomo/constant/`) so stale NAT entries don't linger across sessions.
- `core/mihomo-bridge/log_file.go:143`: `entry.Time.Format(...)` formats raw UTC on Android CGO where Go's `time.Local` lacks tzdata unless an offset is explicitly configured.

## What to fix (root cause only, DO NOT edit `core/mihomo/` submodule!)
1. Inspect `core/mihomo-bridge/main.go`, `core/mihomo/tunnel/tunnel.go`, `core/mihomo/constant/provider/`, `core/mihomo/component/nat/`, and `core/mihomo/adapter/outboundgroup/` to use every real public shutdown/close API available in pinned `core/mihomo v1.19.32` without dirtying the submodule.
2. Tighten `shutdownCore()` in `core/mihomo-bridge/main.go`:
   - `tunnel.OnSuspend()` FIRST (stops new TCP/UDP/inner admission immediately).
   - `core.pendingTun = nil`, `stopTrafficSampler()`.
   - Snapshot & close all active `tunnel.Providers()` (stopping background health-check goroutines/timers) and any `tunnel.RuleProviders()` implementing `io.Closer`, plus any `tunnel.Proxies()` whose proxy/adapter implements `io.Closer` (check carefully for nil/double-close safety and avoid blocking forever on slow closes — note `C.ProxyAdapter.Close()` if present).
   - Close `route` controller + `waitForControllerClose`, close all listeners (`HTTP`, `Socks`, `Redir`, `TProxy`, `Mixed`, `ShadowSocks`, `Vmess`, `Tuic`, `PatchTunnel`, `PatchInboundListeners`, `dns.ReCreateServer`, `listener.ReCreateTun`), `inner.New(nil)`.
   - Close all live connections in `statistic.DefaultManager.Range(...)` (both before/during and after `executor.Shutdown()`). Also clear `tunnel.UpdateProxies(nil, nil)` and `tunnel.UpdateRules(nil, nil, nil)`.
   - Close/reset DNS resolver synchronously (`if r := resolver.DefaultResolver; r != nil { r.ResetConnection(); r.ClearCache() }` — check exact exported method names first!) and clear `resolver.DefaultResolver`, `resolver.DefaultHostMapper`, `resolver.DefaultService`, `resolver.ProxyServerHostResolver`, `resolver.DirectHostResolver`, `ntp.ReCreateNTPService("", 0, "", nil, false)`.
   - Also check `executor.Shutdown()` call order: calling `executor.Shutdown()` before clearing `tunnel` / closing providers & connections vs after — make sure `listener.Cleanup()`, `tproxy.CleanupTProxyIPTables()`, and `resolver.StoreFakePoolState()` still run safely without panicking on nil resolvers (check `StoreFakePoolState()` in `core/mihomo/component/resolver/`!).
   - Log a concise `[Stop] closed connections=N providers=M elapsedMs=...` line for future diagnostics!
3. Check `core/mihomo-bridge/log_file.go`:
   - Add an `atomic` timezone location (`coreLogLocation()`, defaulting to `time.Local`), format `entry.Time.In(coreLogLocation()).Format("01-02 15:04:05.000")`, and export `MihomoSetTimezoneOffset(offsetSeconds C.int)` (in `log_android.go` or `main.go` — wait: check CGO build constraints `//go:build android` vs unit tests! Export in `main.go` or a non-build-tagged helper so Go unit tests can exercise `setCoreLogTimezoneOffset(offsetSeconds int)` cleanly; coordinator will wire `MihomoCore.kt` during integration).
   - Keep `log_file_test.go` passing (update only if asserting specific local offset behavior via `setCoreLogTimezoneOffset`).

## Strict file ownership
- `core/mihomo-bridge/main.go`
- `core/mihomo-bridge/log_file.go`
- `core/mihomo-bridge/log_android.go` (only if needed)
- `core/mihomo-bridge/stop_test.go`
- `core/mihomo-bridge/log_file_test.go`
- Do NOT touch `core/mihomo/`, `app/`, or `mikuray-ui/`.

## Verification & commit
- Write RED→GREEN Go tests in `stop_test.go` and `log_file_test.go`:
  - After `shutdownCore()` / `MihomoStop()`, assert: `tunnel.Status() == tunnel.Suspend`, `inner.GetTunnel() == nil`, `len(tunnel.Proxies()) == 0`, `len(tunnel.Providers()) == 0`, `resolver.DefaultResolver == nil`, provider `Close()` stops further health checks, active TCP connection is closed, and a restarted core (`start(...)`) still comes up cleanly and serves traffic!
  - `setCoreLogTimezoneOffset(8 * 3600)` formats a UTC `entry.Time` (`13:05:06.789`) as `21:05:06.789`.
- Run `(cd core/mihomo-bridge && go test -v ./...)` and check `GOOS=android GOARCH=arm64 CGO_ENABLED=1` build if NDK toolchain is available (note exact result).
- Commit on your child branch as `Yuk1Org <admin@yuk1.org>` (verify `git var GIT_AUTHOR_IDENT` and `git var GIT_COMMITTER_IDENT`, no personal names/emails/trailers). Do NOT push or tag.

## Deliverable
Report back with `worker_done`: child worktree path, branch, commit hash, exact Go test / build results, exact exported symbol name for timezone offset (if added), and summary of shutdown ordering & APIs verified against `core/mihomo v1.19.32`.

Placement: this machine (local), the user requested Orca orchestration for analyzing the logcat and fixing lifecycle bugs with SDD/TDD.