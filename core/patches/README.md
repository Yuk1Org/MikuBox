# Android TUN descriptor ownership

`app:buildMihomoBridge` uses a Go build overlay to replace Mihomo's
`listener/sing_tun/server_notwindows.go` with this local file. The submodule
remains unchanged. Every Android ABI is built with the same overlay.

The Android service lends its detached descriptor for the duration of native
startup and closes it after the call, on success or failure. Just before
sing-tun constructs its device, this adapter duplicates that descriptor. The
listener owns only that duplicate and closes it during failure cleanup or stop.
Errors before constructing the listener do not acquire a duplicate.

The pinned sing-tun v0.4.21 Android/Linux constructor with FileDescriptor > 0
adopts the supplied descriptor without an error path; keep this ownership
contract under review when upgrading the dependency. Non-Android builds retain
the original constructor behavior.

## gVisor detach

`stack_gvisor_filter.go` replaces sing-tun v0.4.21's packet filter in a generated
copy under `app/build/patched`, selected by a separate Go modfile. Its upstream
`Attach(nil)` wraps the nil dispatcher, hiding the detach signal from gVisor's
FD endpoint. The endpoint consequently never stops and joins its packet readers.
After closing the Android descriptor, an idle `ppoll` can retain the TUN file
until the next packet, leaving VPN routes active without a working core.

Preserve nil when detaching; keep the existing filter for a live dispatcher.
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
  dereferences. `tunnel.go` also binds TCP/UDP session dials and NAT senders to
  a cancellable per-session context and exposes `DrainSessions(timeout)` so
  `shutdownCore` aborts and drains in-flight dials before clearing resolver
  globals (eliminating cross-session data races on `ProxyServerHostResolver`
  and stale NAT entries across restarts).
- `doh.go` (`dns/doh.go`) and `doq.go` (`dns/doq.go`): avoid blocking
  `ResetConnection()` behind an in-flight H3/TLS probe (`clientMu`), active
  HTTP/3 requests (`http3Transport.mu` via `closeClient`), or a DoQ handshake
  (`connMu`), by detaching the client/connection under a non-blocking lock and
  closing the detached transport asynchronously.
- `stack_system.go` (`sing-tun/stack_system.go`): replaces the flat 1 s sleep on
  retryable `EADDRNOTAVAIL` listen errors with short capped backoff
  (`20ms -> 50ms -> 100ms -> 200ms`).
- `queue.go` (`common/queue/queue.go`): moves `len(q.items)` checks inside the
  lock in `Pop()` and `Last()` so health-check `Put()` cannot race with
  `URLTest`/`Proxy.LastDelayForTestUrl()` readers under `-race`.
