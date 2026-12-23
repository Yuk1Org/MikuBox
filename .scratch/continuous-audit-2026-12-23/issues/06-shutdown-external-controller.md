# 06: Close external controller listeners on core shutdown

Type: task
Status: resolved
Blocked by: none

## What to build

`shutdownCore()` closes TUN, proxy, DNS, and executor resources but not the
route HTTP/TLS/unix/pipe controller. Profiles or overrides with
`external-controller` leave the controller port open after `MihomoStop()`.

## Acceptance criteria

- [x] Starting with a loopback `external-controller`, reaching `/version`, then calling `MihomoStop()` closes the controller listener.
- [x] Repeated stop/start cycles do not leak controller listeners.
- [x] Other stop cleanup (mixed proxy, TUN state, live connections) remains green.

## Answer

- RED: `(cd core/mihomo-bridge && go test -run TestStopClosesExternalControllerListeners -v .)` → `cycle 0: external controller still accepts connections after stop` (`/tmp/red_06.log`).
- GREEN: focused Go test → PASS, including repeated start/stop cycles; full `go test ./...` → PASS.
- Implementation: `shutdownCore()` now clears route controller listeners via `route.ReCreateServer(&route.Config{})`, tracks configured controller addresses, and waits for them to close; existing proxy/TUN/connection cleanup remains green.
