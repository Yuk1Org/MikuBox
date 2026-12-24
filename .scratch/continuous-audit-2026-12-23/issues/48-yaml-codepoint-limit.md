# 48: Align SnakeYAML codePointLimit with 16 MiB subscription limit

Type: task
Status: resolved
Blocked by: none

## What to build

`AppConfig.MAX_SUBSCRIPTION_BYTES` permits subscriptions and imported YAML
configs up to 16 MiB, and `MihomoSubscriptionUpdater.fetch()` /
`MihomoProfileImporter` enforce that 16 MiB cap. However:

- `MihomoSubscriptionDecoder.isMihomoConfig()` and `yamlParseFailure()` construct
  `LoaderOptions()` with SnakeYAML's default 3 MiB `codePointLimit`. A valid
  3–16 MiB Mihomo YAML subscription downloads cleanly, then `isMihomoConfig()`
  swallows the `YAMLException` and returns `false`, causing import/refresh to
  fail with `"No Mihomo-compatible proxy links"`.
- `ConfigDocument.parse()` caps `codePointLimit` at 8 MiB instead of 16 MiB.
- `MikuRayRoutingMode`, `VpnRoutes`, `NativeProfileProbe`,
  `MikuRayProfileDescription`, `CoreOverrides`, and `ClashMetaFmt` also use
  default 3 MiB `LoaderOptions()` (and `ClashMetaFmt` lacks `SafeConstructor` /
  alias limits).

Add a shared `ConfigDocument.loaderOptions(allowDuplicateKeys: Boolean = false)`
helper using `AppConfig.MAX_SUBSCRIPTION_BYTES.toInt()` and
`maxAliasesForCollections = 50`, and use it with `SafeConstructor` across the
YAML parsers.

## Acceptance criteria

- [x] A valid Mihomo YAML config larger than 3 MiB (and within 16 MiB) is accepted by `MihomoSubscriptionDecoder.toMihomoConfig()` (both default and `validateYamlSyntax = true`).
- [x] `ConfigDocument.parse()` accepts valid YAML configs larger than 8 MiB (within 16 MiB) while still rejecting duplicate keys and documents exceeding 16 MiB.
- [x] `MikuRayRoutingMode.configuredOptions()`, `VpnRoutes.selected()`, `NativeProfileProbe.prepare()`, `MikuRayProfileDescription.singleNode()`, `CoreOverrides.proxyCredentials()`, and `ClashMetaFmt.parse()` handle valid >3 MiB YAML configs with `SafeConstructor` and bounded aliases.
- [x] Existing YAML, subscription, and regression tests remain green.

## Answer

- RED: `YamlCodePointLimitTest.parsersAcceptValidYamlAboveDefaultThreeMibLimit`
  failed with `IllegalStateException: No Mihomo-compatible proxy links found`
  on a valid 3.06 MiB Mihomo YAML because SnakeYAML's default 3 MiB
  `codePointLimit` threw and was swallowed;
  `configDocumentAcceptsAboveEightMibAndEnforcesSixteenMibAndDuplicateLimits`
  failed on an 8.06 MiB document.
- GREEN: Added `ConfigDocument.loaderOptions(allowDuplicateKeys: Boolean = false)`
  setting `codePointLimit = AppConfig.MAX_SUBSCRIPTION_BYTES.toInt()` and
  `maxAliasesForCollections = 50`, and switched `ConfigDocument.parse`,
  `MihomoSubscriptionDecoder`, `MikuRayRoutingMode`, `VpnRoutes`,
  `NativeProfileProbe`, `MikuRayProfileDescription`, `CoreOverrides`, and
  `ClashMetaFmt` to use it with `SafeConstructor`. `YamlCodePointLimitTest`,
  `RegressionTest`, and `MikuRayNativeProfileRoundTripTest` passed.
