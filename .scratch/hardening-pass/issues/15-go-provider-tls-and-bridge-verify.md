# 15: Fold provider TLS override test into real Go handshake test and verify Go bridge

Type: task
Status: ready-for-agent
Blocked by: none

## What to build

Once Go and the `core/mihomo` submodule are available locally:

- Fold `TestGlobalTLSVerificationReachesProviderOverrides` in `core/mihomo-bridge/settings_test.go` into the real `start()` vertical test `TestTLSVerificationControlsRealProxyHandshake` (using a local `httptest` provider server serving a proxy YAML with `skip-cert-verify: true` and `udp: true`), verifying both direct nodes and provider overrides obey `miku-tls-verify` while preserving unrelated override fields.
- Verify `./gradlew :app:testMihomoBridge --console=plain` passes across all Go bridge tests (including our prior edits to `settings_test.go`, `stop_test.go`, `main.go`, `log_android.go`).

## Acceptance criteria

- [ ] `TestGlobalTLSVerificationReachesProviderOverrides` is folded into `TestTLSVerificationControlsRealProxyHandshake` (no isolated helper test left).
- [ ] `./gradlew :app:testMihomoBridge --console=plain` passes locally with zero failures.

## Comments
