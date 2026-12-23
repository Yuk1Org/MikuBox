# 22: Reject rawless composite profiles instead of silently dropping them

Type: task
Status: resolved
Blocked by: none

## What to build

Legacy `.mikuray` payloads may contain `POLICYGROUP` or `PROXYCHAIN` profiles
with no `raw` configuration. `importPayload()` routes them through
`ProfileItem.toShareLink()`, which has no representation for either composite
type and throws. In a single-profile payload the exception is swallowed and
import returns `0`; in a group payload the created group and any earlier members
are rolled back. The importer currently reports neither case as an explicit
incompatibility.

Do not synthesize an empty Mihomo proxy group that cannot preserve the legacy
membership or chain. Detect unsupported rawless composite entries before any
mutation and surface the incompatibility instead of silently succeeding or
leaving partial state.

## Acceptance criteria

- [x] A rawless `POLICYGROUP` or `PROXYCHAIN` payload fails explicitly before creating any group or profile.
- [x] No partial group, profile, or mirror entry remains after that failure.
- [x] Supported rawless node links and raw YAML imports remain unchanged.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.MikuRayNativeProfileRoundTripTest.legacyRawlessPolicyGroupAndProxyChainImportAsCustomProfiles' --no-daemon --console=plain`
  → `expected:<2> but was:<0>` (`/tmp/ticket-22-rawless-composites-red.log`).
- GREEN: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.MikuRayNativeProfileRoundTripTest' --no-daemon --console=plain`
  → 7 tests passed (`/tmp/ticket-22-green3.log`).
- Implementation: `MikuRayGroupFileManager.importPayload()` rejects rawless `POLICYGROUP`/`PROXYCHAIN` entries before creating a group or profile instead of synthesizing an empty, non-equivalent proxy group; supported rawless node links and raw YAML imports keep their existing path.
