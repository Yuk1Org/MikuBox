# 54: Parse bracketed IPv6 endpoints in WireguardFmt.parseWireguardConfFile

Type: task
Status: resolved
Blocked by: none

## What to build

`WireguardFmt.parseWireguardConfFile()` splits `Endpoint` with
`endpoint.split(":", limit = 2)`, corrupting bracketed IPv6 endpoints such as
`Endpoint = [2001:db8::1]:51820` into `server = "[2001"` and
`serverPort = "db8::1]:51820"`.

Parse bracketed IPv6 endpoints properly (`[host]:port` -> `host`, `port`) and
preserve IPv4 / hostname `host:port` parsing (and bare host without port).

## Acceptance criteria

- [x] `Endpoint = [2001:db8::1]:51820` parses as `server = "2001:db8::1"` and `serverPort = "51820"`.
- [x] `Endpoint = 198.51.100.7:51820` parses as `server = "198.51.100.7"` and `serverPort = "51820"`.
- [x] `Endpoint = [2001:db8::1]` (no port) parses as `server = "2001:db8::1"` and `serverPort = ""`.
- [x] `FmtParsingRegressionTest` passes.

## Answer

- RED: `FmtParsingRegressionTest.wireguardConfParsesBracketedIpv6AndIpv4Endpoints`
  failed with `expected:<2001:db8::1> but was:<[2001>`.
- GREEN: Updated `WireguardFmt.parseWireguardConfFile()` to parse bracketed
  IPv6 endpoints before splitting `:port`. `FmtParsingRegressionTest` passed.
