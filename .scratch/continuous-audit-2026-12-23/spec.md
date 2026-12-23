# MikuBox Continuous Audit — 2026-12-23

## Goal

Continue a self-driven bug audit of the MikuBox repository. Only findings with a
closed production call path and a deterministic reproduction seam enter this
pass. Every accepted finding gets a local SDD ticket and a red → green TDD fix,
followed by integrated verification, two-axis review, and an anonymous commit.

## Agreed Test Seams

1. **Profile lifecycle seam**: `MihomoProfileStore`, `MikuRayProfiles`,
   `MikuRayProfileSync`, `MmkvManager.removeAllServer`, and
   `MikuRayGroupFileManager`. Catches legacy-mirror operations that do not reach
   the canonical native profile store.
2. **Traffic accounting seam**: `MainViewModel` reset methods,
   `MihomoTrafficStore`, `MihomoTrafficDelta`, `VpnController`, and
   `MikuVpnService`. Catches resets and core reloads that leave stale baselines.
3. **Native bridge seam**: `core/mihomo-bridge` real `start()`/`shutdownCore()`
   and `MihomoCore.proxyEndpoint()`. Catches resources surviving stop and
   protocol probes misclassified as TCP-capable.
4. **Theme import seam**: `ThemeShareManager.importFrom` with Robolectric URI
   streams and asset directories. Catches validation that mutates or reports
   success before the complete theme is proven valid.
5. **Routing/group UI seam**: `ProxyGroupsActivity` + `ProxyMemberAdapter`.
   Catches duplicate selected rows for pinned automatic groups.
6. **User asset seam**: `UserAssetUrlActivity` and
   `UserAssetViewModel` with the canonical `filesDir/mihomo` directory. Catches
   metadata-only deletion that leaves downloaded files behind.

## Non-Goals

- Do not weaken anonymity rules. Every commit must use `Yuk1Org` as author and
  committer with no personal trailers.
- Do not change unrelated product semantics, including whether DIRECT traffic
  is included in profile usage counters.
- Do not remove existing UI behavior or broaden cleanup beyond the ticket scope.
- Do not claim emulator-only checks when only JVM/Robolectric/Go verification
  ran.

## Definition of Done (per ticket)

- Acceptance criteria are checked off with test names and commands.
- Focused red→green evidence exists for each bug.
- Full `:app:testDebugUnitTest`, `locale-coverage.py --ci`, `lintDebug`, and
  Go bridge tests pass where applicable.
- Standards + Spec review findings are resolved.
- Ticket contains `## Answer` and `Status: resolved`, with a pointer in `map.md`.
