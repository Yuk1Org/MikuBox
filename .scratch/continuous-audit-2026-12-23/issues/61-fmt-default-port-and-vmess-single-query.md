# 61: Default omitted URI port to 443 and accept single-param vmess:// links in fmt parsers

Type: task
Status: resolved
Blocked by: none

## What to build

`TrojanFmt.parse()`, `Hysteria2Fmt.parse()`, `VlessFmt.parse()`, and
`VmessFmt.parseVmessStd()` assign `uri.port.toString()` unconditionally. When
a share link omits the port (e.g. `trojan://pw@example.com#Name` or
`hy2://pw@example.com?sni=example.com#Name`), `URI.port` is `-1`, storing
`serverPort = "-1"` instead of `443` (unlike `MihomoSubscriptionDecoder`).

Additionally, `VmessFmt.parse()` requires both `?` and `&` to dispatch to
`parseVmessStd()`, so a valid single-parameter link such as
`vmess://uuid@example.com:443?security=tls#Name` falls through to Base64
decoding and returns `null`.

Default omitted ports (`uri.port <= 0`) to `"443"` across all four parsers,
and dispatch `vmess://` links containing `?` (with `@`) to `parseVmessStd()`.

## Acceptance criteria

- [x] `TrojanFmt.parse`, `Hysteria2Fmt.parse`, `VlessFmt.parse`, and `VmessFmt.parse` default omitted ports to `"443"` instead of `"-1"`.
- [x] `VmessFmt.parse("vmess://uuid@example.com:443?security=tls#Name")` parses via `parseVmessStd()`.
- [x] Explicit ports remain preserved.
- [x] `FmtParsingRegressionTest` passes.

## Answer

- RED: `FmtParsingRegressionTest.fmtParsersDefaultOmittedPortTo443AndParseSingleParamVmess`
  failed with `expected:<[443]> but was:<[-1]>`.
- GREEN: Updated `TrojanFmt`, `Hysteria2Fmt`, `VlessFmt`, and `VmessFmt` to
  default omitted URI ports to `"443"`, and updated `VmessFmt.parse()` to
  dispatch `vmess://` links with `?` and `@` to `parseVmessStd()`.
  `FmtParsingRegressionTest` and `SchemesAndSubRefreshTest` passed.
