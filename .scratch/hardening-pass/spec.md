# MikuBox Hardening, Dead-UI Completion & Vertical-Slice Test Spec

## Goal

1. Audit and prune ineffective horizontal unit tests across JVM and Go suites so only refactor-safe, mutation-sensitive vertical-slice tests remain.
2. Eliminate P0 crashes/security vulnerabilities, P1 functional bugs, dead pages, dead buttons, unwired settings, and P2 UX/resource defects discovered by full-repo audit.
3. Execute every ticket through the SDD × TDD loop:
   - Claim ticket (`Status: claimed`) before work
   - Fresh Gemini Helium worker context per ticket
   - Red → Green TDD at declared seams (never rewrite red-phase tests to match broken output)
   - Deterministic gates (`./gradlew :app:testDebugUnitTest`, `python3 tools/locale-coverage.py --ci`, `./gradlew :app:lintDebug` where runnable)
   - Two-axis review (Standards axis + Spec axis in separate Helium reviewers)
   - Resolve ticket (`## Answer` + `Status: resolved` + decision pointer in `map.md`)

## Agreed Test Seams

1. **Subscription Decoder & Form-to-YAML Seam**: `MihomoSubscriptionDecoder.toMihomoConfig(context, source)` (and `MikuProfileFormSaver.save` where applicable) parsed back with SnakeYAML.
   - Catches: duplicate node names, scalar typing corruption, Base64 decoding, protocol field loss, invalid YAML.
   - Misses: live Mihomo Go parser edge cases (requires Go toolchain / emulator).
2. **Subscription Fetch & Import Seam**: `MihomoProfileImporter.importUri(context, uri)`, `MihomoSubscriptionUpdater.update(context, profile)`, `MikuSubscriptions.saveAndRefresh(...)` against an in-process HTTP `ServerSocket`.
   - Catches: scheme gaps, size limits, redirect downgrade/non-HTTP crashes, `Proxy-Authorization` headers, retry semantics, single-subscription refresh scope.
   - Misses: TLS pinning against real external servers.
3. **Backup Export / Import Seam**: `com.mikubox.mihomo.core.BackupManager` and `com.miku.ray.ui.backup.BackupManager` with temp files / `SharedPreferences`.
   - Catches: path traversal, pre-allocation DoS, malformed store atomicity, temp-file leaks.
   - Misses: SAF document picker UI interactions.
4. **Routing, Profile Lifecycle & Settings Seam**: `MihomoProfileStore`, `MikuRayProfiles`, `MikuRayRoutingMode`, `MihomoCoreSettings.overridesJson(context)`, `MikuRayCoreBridge`, `CoreOwnership`, `VpnController` / `ConnectionStatus`.
   - Catches: orphaned per-profile keys, stale profile selection crashes, `pendingRestart` leakage, config override emission, `ANYTLS` edit dispatch.
   - Misses: Android framework foreground-service scheduling quirks (verified via `androidTest` on emulator).
5. **Traffic & Notification Seam**: `TrafficController`, `MihomoTrafficDelta`, `MikuVpnService` notification/alert preference integration (via Robolectric where observable).
   - Catches: chain-depth inflation, zero-window division, session vs total counters, alert preference honoring.
   - Misses: actual audio hardware playback.
6. **Manifest, Navigation & Search Index Seam**: Robolectric/static manifest & preference-search checks covering registered activities, intent schemes, `SettingsActivity` ignored keys, `GroupServerFragment` edit dispatch, and `WeatherHelper` formatting.
   - Catches: unregistered shortcut targets, dead manifest entries, hidden settings leaking into search, wrong editor activity routing, hardcoded Celsius output.
   - Misses: visual polish / TalkBack layout rendering (`tools/a11y-audit.py` on emulator).

## Non-Goals

- Do **not** restore intentional v0.2.11 removals (no boot start, no recovery guard, `START_NOT_STICKY`, no stop grace, no on-demand auto-connect).
- Do **not** weaken anonymity rules (all commits must use `Yuk1Org <admin@yuk1.org>`, no personal identifiers in docs/branches/code/trailers).
- Do **not** touch `mikuray-ui` vendor resources carelessly; any new string key must be added across all supported locales so `tools/locale-coverage.py --ci` stays green.
- Do **not** fabricate Go test passes on a host without `go` installed; mark Go-only verification explicitly.
- Do **not** rewrite upstream `core/mihomo` submodule (not checked out here).

## Definition of Done (per ticket)

- Acceptance criteria checked off with verifiable evidence (test name + command output or static/runtime verification).
- Deterministic gates pass (`:app:testDebugUnitTest`, `locale-coverage.py --ci`, `:app:lintDebug` when changed files touch Android resources/manifests/linted code).
- Two-axis review (Standards + Spec) reported separately with zero unresolved blockers.
- Ticket updated with `## Answer` and `Status: resolved`, plus pointer line appended to `map.md`.
