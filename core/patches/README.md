# Android TUN descriptor ownership

`app:buildMihomoBridge` uses a Go build overlay to replace Mihomo's
`listener/sing_tun/server_notwindows.go` with this local file. The submodule
remains unchanged. Every Android ABI is built with the same overlay.

The Android service lends its detached descriptor for the duration of native
startup and closes it after the call, on success or failure. Just before
sing-tun constructs its device, this adapter duplicates that descriptor. The
listener owns only that duplicate and closes it during failure cleanup or stop.
Errors before constructing the listener do not acquire a duplicate.

The pinned sing-tun v0.4.27 Android/Linux constructor with FileDescriptor > 0
adopts the supplied descriptor without an error path; keep this ownership
contract under review when upgrading the dependency. Non-Android builds retain
the original constructor behavior.

## gVisor detach

`stack_gvisor_filter.go` replaces sing-tun v0.4.27's packet filter in a generated
copy under `app/build/patched`, selected by a separate Go modfile. Historically,
upstream `Attach(nil)` wrapped the nil dispatcher, hiding the detach signal from
gVisor's FD endpoint so an idle `ppoll` retained the closed TUN file until the
next packet. The pinned sing-tun v0.4.27 already includes the `if dispatcher == nil`
guard; this overlay is retained with a regression test to prevent regressions on
future upgrades.

The module cache is never edited. `./gradlew :app:testMihomoBridge` and every ABI
build consume the same generated module and overlay, and the regression test checks that
the underlying endpoint receives a real nil dispatcher.

## Concurrency & reconnect latency overlays

- `route_server.go` (`hub/route/server.go`): serializes HTTP/TLS/Unix/Pipe
  controller close and replace with per-server mutexes so stop/restart cycles
  cannot race or close a newly started controller.
- `tunnel.go` (`tunnel/tunnel.go`), `inner_tcp.go` (`listener/inner/tcp.go`),
  & `log.go` (`log/log.go`): protects `Proxies()`, `Rules()`, `Providers()`,
  `Listeners()`, `mode`, `snifferDispatcher`/`sniffingEnable`, `inner.tunnel`,
  and `log.level` against concurrent shutdown/read data races and nil-sniffer
  dereferences. `tunnel.go` replaces the global `WaitGroup` with per-session
  `sessionState` tracking (covering TCP/UDP dials and `sender.Process`), passes
  session context into `resolveMetadata`/`match` (`ResolveIP` and rematch
  dials), snapshots rules/proxies before blocking helpers so `configMux.RLock()`
  is not held across DNS lookups, guards nil proxy results, and exposes
  `DrainSessions(timeout)`. `inner_tcp.go` validates `SetRemoteAddress` before
  allocating `N.Pipe()`.
- `dns_resolver.go` (`dns/resolver.go`): binds background singleflight fetches,
  stale-cache refreshes, retries, and async AAAA lookups to a per-resolver
  context and exposes `Shutdown()` so `shutdownCore()` cancels and drains them
  before clearing resolver globals. Retry checks guard `!r.isShutdown() && ret != nil`
  before reading `ret.Opcode` so shutdown racing singleflight entry cannot panic
  the caller or monitor goroutine.
- `doh.go` (`dns/doh.go`) and `doq.go` (`dns/doq.go`): avoid blocking
  `ResetConnection()` behind an in-flight H3/TLS probe (`clientMu`), active
  HTTP/3 requests (`http3Transport.mu` via `closeClient`), or a DoQ handshake
  (`connMu`), coalesce concurrent deferred resets via `resetPending`, track
  `resetEpoch`/`clientEpoch`/`connEpoch` so delayed resets never wipe newer
  connections, and nil out the closed client/connection in `Close()`.
- `stack_system.go` (`sing-tun/stack_system.go`): replaces the flat 1 s sleep on
  retryable `EADDRNOTAVAIL` listen errors with short capped backoff
  (`20ms -> 50ms -> 100ms -> 200ms`).
- `queue.go` (`common/queue/queue.go`): moves `len(q.items)` checks inside the
  lock in `Pop()` and `Last()`, zeroes popped slots and compacts the backing
  slice so drained entries are released to GC.
- `mixed.go` (`listener/mixed/mixed.go`), `http_server.go`
  (`listener/http/server.go`), `socks_tcp.go` (`listener/socks/tcp.go`),
  `socks_udp.go` (`listener/socks/udp.go`), and `redir_tcp.go`
  (`listener/redir/tcp.go`): make `closed` an `atomic.Bool` to eliminate the
  data race between `Close()` and the accept/read goroutine, and close the bound
  TCP listener on post-`Listen` error paths in `mixed`, `http`, and `socks` TCP.
- `nat_table.go` (`component/nat/table.go`): adds `CompareAndDelete(key, sender)`
  using `xsync.Map.Compute` so stale UDP dial error/cancel paths in `tunnel.go`
  never evict a newer session's NAT entry for the same `key`.
