# 10: Clean orphaned profile keys, fix ProxyGroups threading/streaming, description parser, and minor Go/core leaks

Type: task
Status: resolved
Blocked by: 01

## What to build

Address remaining data hygiene, threading, parser robustness, and resource-leak defects:

- Delete orphaned per-profile entries (`routing:$id`, `routing-policies:$id`, `group:$id:*`, `exit:$id`, `cache:$id`, and traffic `$id.*`) when `MihomoProfileStore.remove(context, id)` removes a profile.
- Avoid comma-delimiter truncation in live traffic reporting so proxy/group names containing `,` do not lose traffic deltas.
- Replace `MikuRayProfileDescription`'s naive line/comma flow parser with SnakeYAML so quoted commas/colons and multi-line values parse accurately.
- Avoid calling `selectGroupMember()` synchronously on the main thread in `ProxyGroupsActivity.pick()`, stream `testGroup()` latency updates incrementally as each finishes instead of blocking on `awaitAll()`, and avoid unconditionally burying the "Automatic" option at the bottom when sorting by delay (or preserve expected order).
- Fix `WebDavManager.ensureRemoteDirs` silent exception swallow (log or surface failure) and `NativeProfileProbe` network selection (`chooseUnderlyingNetwork` instead of `allNetworks.firstOrNull`).
- Note Go-side items (`core/mihomo-bridge/log_android.go` unclosed fd in `setStderrFile`, `core/mihomo-bridge/main.go` missing `keep_alive_idle` in `effectiveSummary`): fix cleanly and explicitly record as CI-verified only if `go` is unavailable locally.

## Acceptance criteria

- [x] Removing a profile cleans up its routing, routing-choice, and traffic preference keys without touching other profiles' keys (delimiter-safe).
- [x] A proxy name containing a comma (and quotes/newlines) preserves its traffic delta through the JSON array reporting seam (with whitespace-safe JSON detection, `isNull` guards, and legacy CSV fallback).
- [x] `MikuRayProfileDescription.singleNode` accurately parses flow mappings containing quoted commas/colons using SnakeYAML `SafeConstructor` and rejects non-scalar YAML values.
- [x] `ProxyGroupsActivity.pick()` runs off the main thread with rapid-tap cancel+join serialization and finishing/tab-switch guards; `testGroup()` and single-row `probe()` update incrementally with tab-switch guards and keep "Automatic" first.
- [x] `WebDavManager.ensureRemoteDirs` logs MKCOL failures, and `NativeProfileProbe` prefers validated/Wi-Fi networks via `chooseUnderlyingNetwork`.
- [x] Go fd-leak (`log_android.go` closing `file` only when `fd != 2` after `unix.Dup2`) and `main.go` `keep_alive_idle` in `effectiveSummary` are fixed cleanly (CI-only verification required because `go` is unavailable locally).

## Comments

- Spec review: PASS. Standards review: 0 Blockers; applied 5 hardenings in `851918d` (whitespace-tolerant JSON array parsing + null guards, scalar-only YAML checks, `pick()` serialization & tab/lifecycle guards + single-row `probe()` guard, `fd != 2` close guard in `log_android.go`, and 3 new tests).
- Minor note: `CoreSeam.kt:48` KDoc still mentions legacy `tag,direction,bytes` format; `ProxyMemberAdapter.updateProbe` remains unused on `ProxyGroupsActivity`.

## Answer

Merged anonymously into `chore/setup-agent-skills` at `f743281` (commits `0df97b1` + `851918d`, both `Yuk1Org <admin@yuk1.org>`).
Verified green after merge: `./gradlew :app:testDebugUnitTest --console=plain` (`BUILD SUCCESSFUL in 1s`, including `ProfileCleanupAndGroupsTest` 7/7) and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`). Go edits (`core/mihomo-bridge/log_android.go`, `core/mihomo-bridge/main.go`) require CI verification because `go` is absent locally.
