# 10: Clean orphaned profile keys, fix ProxyGroups threading/streaming, description parser, and minor Go/core leaks

Type: task
Status: ready-for-agent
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

- [ ] Removing a profile cleans up its routing, routing-choice, and traffic preference keys without touching other profiles' keys.
- [ ] A proxy name containing a comma preserves its traffic delta through the reporting seam.
- [ ] `MikuRayProfileDescription.singleNode` accurately parses flow mappings containing quoted commas/colons.
- [ ] `ProxyGroupsActivity.pick()` runs off the main thread and `testGroup()` updates rows incrementally as results complete.
- [ ] `WebDavManager.ensureRemoteDirs` does not swallow errors silently, and `NativeProfileProbe` prefers validated/Wi-Fi networks via `chooseUnderlyingNetwork`.
- [ ] Go fd-leak / `keep_alive_idle` status is cleanly documented in `## Answer` (noting whether `go test` ran or requires CI).

## Comments
