# 01: Prune invalid horizontal tests and consolidate overlapping slices

Type: task
Status: resolved
Blocked by: none

## What to build

Audit and prune the JVM and Go test suites so every remaining test exercises a meaningful vertical chain through public seams with independent expected values:

- Remove the 12 trivial/duplicate/pure-helper JVM tests (`countryNameDoesNotHideValidCountryCode`, `probeFailureLineSeparatesDeadExitFromDeviceOffline`, `androidVpnInterfaceOptions`, `newSubscriptionCanDisableAutomaticUpdates`, `localProfileIsNotMistakenForSubscription`, `nativeJsonAndFullYamlKeepRulesAndGroups`, `notificationSpeedFirstBeatReportsZeroes`, `notificationSpeedDerivesRatesFromCounterDeltas`, `notificationSpeedClampsCounterResetAndZeroWindow`, `notificationKeepsExitHeadAndCapsOnlyTheIsp`, `notificationExitRetryStaysNearTheWarmUpWindow`, `connectionTestRacesDistinctEndpointsAndNamesTheOneThatFailed`).
- Fold the 17 overlapping JVM tests into their enclosing vertical-slice tests without losing any unique behavioral assertion (e.g. case-insensitive duplicate group rejection, null-id initial 503 retry, script enable toggle, CIDR rejection, anytls negative cases, YAML 1.1 bool/float keys, custom GLOBAL members, unsupported backup version keeping prefs intact, malformed config edit guard, backup preflight on invalid backup, DNS/sniffer/core settings observed through `overridesJson`, CoreOwnership idempotency/handover, decoder comment rejection).
- Remove the 2 isolated Go helper tests (`TestProcessLookupUsesOriginalFakeIPSocket`, `TestDnsFilterOverridePreservesUntouchedProfileFields`) and fold the 2 narrow Go tests (`TestGlobalTLSVerificationReachesProviderOverrides`, `TestShutdownInvalidatesTunConfiguration`) into the real `start()` / `shutdownCore()` vertical tests.
- Keep all 4 `androidTest` E2E smoke suites and `NetworkProbeActivity` intact.

## Acceptance criteria

- [x] None of the 12 trivial/duplicate JVM tests remain.
- [x] All unique behavioral assertions from the 17 merged JVM tests remain covered inside vertical-slice tests.
- [x] None of the 2 isolated Go helper tests remain; TUN invalidation moved into `TestStopClosesMixedTCPAndUDPListeners` (Go edits flagged CI-only because `go` is absent locally; `TestGlobalTLSVerificationReachesProviderOverrides` deferred until Go CI can verify provider loading).
- [x] No production code is weakened or deleted merely to satisfy pruning.
- [x] `:app:testDebugUnitTest` passes after pruning (`BUILD SUCCESSFUL` with JDK 21.0.13.1), and `tools/locale-coverage.py --ci` passes.

## Comments

## Answer

Pruned horizontal tests and consolidated overlapping slices (`3 files changed, 168 insertions(+), 383 deletions(-)`):
- `RegressionTest.kt`: 69 → 40 vertical-slice `@Test` methods (−12 removed, −17 folded while preserving every unique assertion).
- `core/mihomo-bridge/settings_test.go` + `stop_test.go`: 13 → 10 `func Test` functions (removed 2 isolated helper tests; folded `TestShutdownInvalidatesTunConfiguration` into `TestStopClosesMixedTCPAndUDPListeners`). Note: Go edits require CI verification because `go` is unavailable locally.
- Verified green: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --console=plain` (`BUILD SUCCESSFUL in 2m 43s`) and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`).
- Kept all 5 `app/src/androidTest/` files intact.
