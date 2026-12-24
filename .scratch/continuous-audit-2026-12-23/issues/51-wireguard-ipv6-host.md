# 51: Parse bracketed IPv6 hosts and ports accurately in MihomoSubscriptionDecoder

Type: task
Status: resolved
Blocked by: none

## What to build

On Android API < 29 (this app supports `minSdk = 24`, and Robolectric SDK 28
matches it), `android.net.Uri.getHost()` and `getPort()` misparse bracketed IPv6
authorities such as `[2001:db8::1]:51820` as `host = "[2001"` and `port = -1`.
In addition, `wireguard()` did not strip surrounding `[` and `]` from the host.

As a result, URI-based decoders (`vless`, `trojan`, `hysteria`, `hysteria2`,
`anytls`, `tuic`, `wireguard`, `socks`, `http`, `ssh`) corrupt bracketed IPv6
node addresses and drop or rewrite their ports.

Add a shared `parseHostPort(uri: Uri)` helper that parses bracketed IPv6
literals from `uri.encodedAuthority` (after the last `@`), returns the bare
IPv6 address and validated port, and reuse it across all URI-based decoders in
`MihomoSubscriptionDecoder`.

## Acceptance criteria

- [x] Bracketed IPv6 links with explicit ports decode with the bare IPv6 `server` and exact `port` for `wireguard`, `vless`, `trojan`, `hysteria2`, `anytls`, `tuic`, and `socks5`.
- [x] Bracketed IPv6 links without an explicit port fall back to each protocol's default port (and `wireguard`/`anytls` still require an explicit port).
- [x] Existing `SubscriptionDecoderTest` cases remain green.

## Answer

- RED: `SubscriptionDecoderTest.uriDecodersParseBracketedIpv6HostsAndPorts`
  dropped `wireguard` and `anytls` and corrupted `vless`, `trojan`, `hy2`,
  `tuic`, and `socks5` to `server = "[2001"` with default port `443`/`1080`
  because `android.net.Uri` on API 28 splits on the first `:` inside bracketed
  IPv6 authorities.
- GREEN: Added `parseHostPort(uri: Uri)` in `MihomoSubscriptionDecoder` to
  parse bracketed IPv6 hosts and ports from `uri.encodedAuthority` and reused
  it across all URI-based decoders. `SubscriptionDecoderTest` passed.
