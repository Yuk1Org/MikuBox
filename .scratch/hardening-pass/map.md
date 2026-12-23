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

## Fog / Open Environment Constraints

- `go` toolchain and `core/mihomo` submodule are absent locally, so Go bridge compilation/tests (`:app:testMihomoBridge`) and full APK native build (`:app:assembleDebug`) cannot execute here unless provisioned; Go changes (if any) must be flagged as CI-verified only.
- `app/build.gradle.kts` pins `buildToolsVersion = "36.1.0"` and `ndkVersion = "29.0.13599879"` while SDK currently has `36.0.0` and `29.0.14206865`; baseline Gradle task result pending (`task-74`).
- `tools/a11y-audit.py` and `androidTest` require booting AVD `eta34` with an APK (depends on native bridge build).
