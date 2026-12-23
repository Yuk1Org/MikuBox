# 05: Exclude Hysteria2 from raw TCP probes

Type: task
Status: resolved
Blocked by: none

## What to build

Mihomo reports a Hysteria2 node's runtime type as `"Hysteria2"`, while the TCP
probe filter only checks `"hysteria2"`/other QUIC types. A raw TCP probe therefore
tests the QUIC endpoint and returns a false failure or false latency.

## Acceptance criteria

- [x] `MihomoCore` filters Hysteria2's runtime type name case-insensitively, along with the existing QUIC/WireGuard types.
- [x] A pure/table-driven test covers `Hysteria2`, `hysteria2`, `hysteria`, `tuic`, `wireguard`, and a TCP-capable node.
- [x] A bridge-backed endpoint test confirms a Hysteria2 profile does not produce a raw TCP endpoint.

## Answer

- RED evidence: before the fix, bridge output exposed `Hysteria2` runtime type and the Kotlin filter only listed the legacy QUIC/WireGuard names, so the raw TCP probe path accepted `Hysteria2`; the new bridge and Kotlin tests reproduce that classification gap.
- GREEN: `./gradlew :app:testDebugUnitTest --tests com.mikubox.mihomo.ProxyEndpointFilteringTest --no-daemon --console=plain` → BUILD SUCCESSFUL; `(cd core/mihomo-bridge && go test -run 'TestHysteria2Profile' -v .)` → PASS; full unit suite → 178 tests, 0 failures; full Go bridge suite → PASS.
- Implementation: `MihomoCore.proxyEndpoint()` now parses runtime JSON through `ProxyEndpointFilter` with case-insensitive Hysteria/Hysteria2/Hy2/TUIC/WireGuard exclusions; Go `MihomoProxyEndpoint` filters non-TCP probe types and returns `{}` for Hysteria2.
