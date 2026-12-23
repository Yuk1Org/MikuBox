# Hardening Pass Map

## Notes (Exploration Pointers)

- Branch renamed to anonymous `chore/setup-agent-skills`.
- Environment: Android SDK at `/opt/homebrew/share/android-commandlinetools` (`build-tools/36.0.0`, `cmake/3.22.1`, `ndk/28.2.13676358`, `ndk/29.0.14206865`, `platforms/android-33..37.2`, `system-images/android-34`, AVD `eta34`). JDK 17 at `/opt/homebrew/opt/openjdk@17`. `go` is NOT installed and `core/mihomo` submodule is uninitialized (`-88dcbf7f...`).
- Model rule: ALL agents/subagents must use Gemini Helium (`Gemini Helium (XHigh)` or `Gemini Helium (High)`).
- Three read-only audits completed on 2026-12-23:
  - Test audit: `RegressionTest.kt` (69 = 40 KEEP + 17 MERGE + 12 REMOVE), `androidTest` (5 files, all KEEP), `core/mihomo-bridge/*_test.go` (13 = 9 KEEP + 2 MERGE + 2 REMOVE), `tools/*.py` (4 vertical verification tools).
  - Core/bridge audit: 2 P0, 12 P1, 11 P2.
  - UI/navigation audit: 1 P0, 8 P1, 16 P2.

## Key Decisions-so-far

- Spec defined at `.scratch/hardening-pass/spec.md` with 6 agreed test seams and non-goals preserving v0.2.11 manual-only VPN semantics.
- Tickets are split as vertical slices under `.scratch/hardening-pass/issues/01..10-*.md`.
- Ticket 01 runs first so subsequent TDD tickets build on a pruned, clean vertical-slice suite.
- [01 resolved](issues/01-prune-horizontal-tests.md): JVM tests 69 → 40, Go tests 13 → 10 (CI-only verify for Go), all 5 `androidTest` files kept. Verified green with `openjdk@21` (`21.0.13.1`) and `locale-coverage.py --ci`.
- Switched orchestration for tickets 02–10 to Orca `/orchestration` (`--agent antigravity --model gemini-helium-xhigh`), one isolated `new-child` worktree per ticket, dedicated per-ticket test classes to prevent merge conflicts in `RegressionTest.kt`.
- [05 resolved](issues/05-manifest-shortcuts-search-and-feedback.md): merged at `3a665d5` (commits `ec1a8a6` + review fix-up `a5279fb`). Two-axis review caught and fixed `SearchConfiguration` parceling NPE, `ScScannerActivity` IO threading, API < 33 Toast locale, and `TilePreferencesActivity` flags/validation. Verified `:app:testDebugUnitTest` (14s) + `locale-coverage.py --ci`. Unblocks Tickets 08 and 09.
- [03 resolved](issues/03-backup-traversal-and-bounded-imports.md): merged at `79f58e0` (commits `b1e04a1` + hardening `cad4618`). Two-axis review passed with atomic WebDAV replace, blank-host redirect guard, and `openCount` assertion added. Verified `:app:testDebugUnitTest` (8s).
- [06 resolved](issues/06-traffic-session-and-alert-settings.md): merged at `86679cb` (commits `4b5e993` + review fix-up `00946df`). Two-axis review caught and fixed `PREF_SPEED_ENABLED` default (`true`), `SoundPlayer` leak/threading, `restartVpn()` disconnect sound, single-source speeds, monotonic clock, and `MikuRayCoreBridge` seam tests. Verified `:app:testDebugUnitTest` (14s) + `locale-coverage.py --ci`.
- [02 resolved](issues/02-decoder-dedupe-and-protocol-symmetry.md): merged at `80a9ecd` (commits `4d8634b` + review fix-up `cbfb0e0`). Two-axis review caught and fixed dotted `plugin-opts` crash/injection, Mihomo `mkcp`/`mkcp-opts.header` schema (`wiki.metacubex.one`), YAML 1.1 keyword keys, C1/surrogate escaping, octal ints, and `vmess` JSON null guards. Verified `:app:testDebugUnitTest` (8s) + `locale-coverage.py --ci`.
- [04 resolved](issues/04-schemes-anytls-edit-and-sub-refresh.md): merged at `de47e35` (commits `6306257` + hardening `9cfc592`). Added `wireguard`/`anytls`/`hysteria2` schemes, `ANYTLS` editor routing, `updateWhenConnectedOnly` preservation, and safe single-sub refresh. Verified `:app:testDebugUnitTest` (1s) + `locale-coverage.py --ci`.
- [08 resolved](issues/08-wire-geo-assets-and-sources.md): merged at `93a0e8f` (commits `417fc91` + review fix-up `95f69e4`). Wired `UserAssetActivity` + `filesDir/mihomo/` + `geox-url` (`mergeSection` in `main.go`, CI-only Go verify) + full sanitization/atomic writes across `UserAsset*` and `SettingsManager`. Verified `:app:testDebugUnitTest` (18s) + `locale-coverage.py --ci`.
- [07 resolved](issues/07-vpn-guards-proxy-auth-and-timeouts.md): merged at `ea2b8d1` (commits `50c2e6d` + review fix-up `3c809be`). Two-axis review caught and fixed HTTPS `CONNECT` auth (`OkHttpClient` + UTF-8 `proxyAuthenticator`), origin credential leak, `pendingRestart` race lock, `!MikuVpnService.running` reset guard, and `latch.countDown()` `finally`. Verified `:app:testDebugUnitTest` (32s, 123/123 total) + `locale-coverage.py --ci`.
- [10 resolved](issues/10-orphan-cleanup-proxygroups-and-core-leaks.md): merged at `f743281` (commits `0df97b1` + review fix-up `851918d`). Cleaned orphan keys, switched traffic delta to lossless JSON array, replaced flow parser with SnakeYAML scalar-checked parser, serialized `ProxyGroupsActivity.pick()`/`probe()`, logged `MKCOL` errors, aligned `NativeProfileProbe` network selection, and fixed Go `log_android.go` fd close + `main.go` `keep_alive_idle` (CI-only Go verify). Verified `:app:testDebugUnitTest` (1s) + `locale-coverage.py --ci`.
- [09 resolved](issues/09-ui-strings-feedback-leaks-and-weather.md): merged at `6c0b616` (commits `6d075fe` + review fix-up `7cd7534`). Fixed 4 wrong string usages, `countryCodeProgressDialog` leak, silent failures, `PerAppProxyActivity` false success, atomic banner saves, hoisted `AppConfig.MAX_SUBSCRIPTION_BYTES`, `WeatherHelper` `Double` F/C formatting, live `SplashActivity` version, and `AppConfig.TG_CHANNEL_URL`. Final integrated gates: `:app:testDebugUnitTest` (142/142), `:app:lintDebug` (PASS), `locale-coverage.py --ci` (OK).
- Follow-up backlog (outside initial 10 tickets): `MainActivity.handleIncomingFileIntent` (dead external `ACTION_VIEW`), `ThemeShareManager.kt:166` (unbounded read), unused legacy UI classes (`RoutingMenuBottomSheet`, `ShareSubBottomSheet`, `SubGroupOptionsBottomSheet`, `RoutingSettingRecyclerAdapter`, `RoutingSettingsViewModel`, `SubSettingRecyclerAdapter`, `QSTileService`), `CoreOverrides` `endpointIndependentNat`/`disableIcmpForwarding` UI exposure, `CoreSeam.kt:48` stale KDoc, `ProxyMemberAdapter.updateProbe` bug, `TestGlobalTLSVerificationReachesProviderOverrides` Go CI consolidation, and CI verification of Go changes (`settings_test.go`, `stop_test.go`, `main.go`, `log_android.go`).
- Always pass `--base-branch chore/setup-agent-skills` on `worker-start` and always pass explicit anonymous `-m` on `git merge` (Orca auto-prefixes local child branches with the GitHub username).

## Fog / Open Environment Constraints

- `go` toolchain and `core/mihomo` submodule are absent locally, so Go bridge compilation/tests (`:app:testMihomoBridge`) and full APK native build (`:app:assembleDebug`) cannot execute here unless provisioned; Go changes (if any) must be flagged as CI-verified only.
- `app/build.gradle.kts` pins `buildToolsVersion = "36.1.0"` and `ndkVersion = "29.0.13599879"` while SDK currently has `36.0.0` and `29.0.14206865`; baseline Gradle task result pending (`task-74`).
- `tools/a11y-audit.py` and `androidTest` require booting AVD `eta34` with an APK (depends on native bridge build).
