# 15: Fold provider TLS override test into real Go handshake test and verify Go bridge

Type: task
Status: resolved
Blocked by: none

## What to build

Once Go and the `core/mihomo` submodule are available locally:

- Fold `TestGlobalTLSVerificationReachesProviderOverrides` in `core/mihomo-bridge/settings_test.go` into the real `start()` vertical test `TestTLSVerificationControlsRealProxyHandshake` (using a local `httptest` provider server serving a proxy YAML with `skip-cert-verify: true` and `udp: true`), verifying both direct nodes and provider overrides obey `miku-tls-verify` while preserving unrelated override fields.
- Verify `./gradlew :app:testMihomoBridge --console=plain` passes across all Go bridge tests (including our prior edits to `settings_test.go`, `stop_test.go`, `main.go`, `log_android.go`).

## Acceptance criteria

- [x] `TestGlobalTLSVerificationReachesProviderOverrides` is folded into `TestTLSVerificationControlsRealProxyHandshake` (no isolated helper test left).
- [x] `./gradlew :app:testMihomoBridge --console=plain` passes locally with zero failures.

## Comments
- Two-axis review: Spec passed and an independent reviewer reran `go test -count=1 ./...` (10/10 including both `TestTLSVerificationControlsRealProxyHandshake` subtests). Standards flagged duplicated stub HTTP response literal; `ef73717` extracts `tlsHTTPOKResponse`. Local Go 1.25 toolchain and `core/mihomo` submodule (`88dcbf7f`) were provisioned to run the bridge tests.

## Answer

Merged anonymously into `chore/setup-agent-skills` at `03f80ae` (commit `fe34ecf`, review fix-up `ef73717`, both `Yuk1Org <admin@yuk1.org>`). Verified green after merge with Go 1.25: `./gradlew :app:testDebugUnitTest :app:testMihomoBridge --console=plain` (`BUILD SUCCESSFUL`; Go bridge 10 tests passed including `TestTLSVerificationControlsRealProxyHandshake` verify=false/true; JVM 152/152), `./gradlew :app:lintDebug :app:assembleDebug --console=plain` (`BUILD SUCCESSFUL`), and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`).
