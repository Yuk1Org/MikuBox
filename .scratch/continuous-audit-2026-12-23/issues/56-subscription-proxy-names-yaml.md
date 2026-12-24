# 56: Parse YAML proxy names properly in MihomoSubscriptionUpdater.proxyNames

Type: task
Status: resolved
Blocked by: none

## What to build

`MihomoSubscriptionUpdater.proxyNames()` uses a line regex that only strips
single quotes (`'...'`). When a subscription switches quoting style (e.g.
`'US Node'` → `"US Node"`), uses double-quoted escapes (`"JP \"1\""`), adds
inline YAML comments (`- name: SG # backup`), or uses flow mappings
(`- {name: HK, type: ss}`), `proxyNames()` reports bogus added/deleted diffs or
misses nodes entirely.

Make `proxyNames()` `internal` and parse the top-level `proxies:` list with
SnakeYAML (`SafeConstructor` + `ConfigDocument.loaderOptions(allowDuplicateKeys = true)`),
matching how the rest of the Mihomo pipeline reads YAML.

## Acceptance criteria

- [x] Double-quoted, single-quoted, commented, and flow-style `proxies` entries extract their exact unquoted names.
- [x] Nested `proxies:` inside `proxy-providers` is ignored.
- [x] Refreshing a subscription whose quoting style changed reports no spurious added/deleted entries.
- [x] Unit tests pass.

## Answer

- RED: `SubscriptionProxyNamesTest.extractsExactNamesAcrossQuotingCommentsAndFlowEntries`
  returned `["\"US Node\"", "\"JP \\\"Fast\\\"\"", "KR's Best", "SG # backup"]`,
  dropping the flow entry `HK` and failing to unquote/strip comments.
- GREEN: Replaced the regex scan in `MihomoSubscriptionUpdater.proxyNames()`
  with SnakeYAML (`SafeConstructor` + `ConfigDocument.loaderOptions(allowDuplicateKeys = true)`).
  `SubscriptionProxyNamesTest` and `SchemesAndSubRefreshTest` passed.
