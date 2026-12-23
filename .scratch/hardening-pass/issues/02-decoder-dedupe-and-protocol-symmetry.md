# 02: Deduplicate proxy names and achieve full protocol/YAML symmetry in subscription decoding

Type: task
Status: ready-for-agent
Blocked by: 01

## What to build

Fix the subscription decoder and protocol URI round-trip so real subscriptions and every manual server form produce valid, lossless Mihomo YAML:

- Deduplicate colliding proxy names sequentially (e.g. `US`, `US 2`, `US 3`) and ensure generated proxy groups reference the deduplicated names.
- Quote YAML scalars that would otherwise be parsed as booleans, nulls, numbers, or broken by embedded newlines (`"true"`, `"false"`, `"null"`, `"123456"`, multiline strings) while still keeping genuine numbers/booleans typed properly where the schema requires them.
- Support URL-safe Base64 subscriptions (`-` and `_`, with or without padding).
- Preserve protocol fields emitted by the app's own server forms and common subscription links:
  - `anytls`: do not feed `hpkp` pin hashes into `client-fingerprint`; keep TLS fingerprint separate.
  - `shadowsocks`: strip IPv6 host brackets and preserve SIP002 `plugin` options.
  - `shadowsocksR`: parse IPv6 hosts safely and preserve `obfsparam`/`protoparam`.
  - `vmess`: preserve `grpc`/`h2`/`http`/`kcp` transports, `fp`, `alpn`, `insecure` (`skip-cert-verify`), and default empty `aid` to `0`.
  - `trojan`: preserve `type` (`ws`/`grpc`), `path`, `host`, `serviceName`, `fp`, `alpn`, and accept both `allowInsecure` and `insecure`.
  - `vless`: preserve `alpn`, `insecure`/`allowInsecure`, `spx`, `headerType`, and `httpupgrade`/`xhttp`/`kcp` transports; empty `security=` must not enable TLS.
  - `hysteria2`: preserve `obfs`, `obfs-password`, `mport`, `pinSHA256`, and `alpn`.
  - `tuic`: preserve `congestion_control`, `udp_relay_mode`, `alpn`, and `disable_sni`.
  - `socks`/`http`/`https`/`ssh`: default `socks`/`socks5` port to `1080`, `ssh` port to `22`, and emit `tls: true` for `https`.

## Acceptance criteria

- [ ] Decoding two `vmess://` links both named `US` produces distinct names (`US`, `US 2`) and valid SnakeYAML with no duplicate proxy names in `proxies` or `proxy-groups`.
- [ ] Passwords/UUIDs/short-ids equal to `"123456"` or `"true"` or containing `\n` parse back as exact `String` values in SnakeYAML.
- [ ] URL-safe Base64 payloads containing `-`/`_` decode into proxies.
- [ ] Each protocol above has independent vertical-slice assertions via `toMihomoConfig` parsed back with SnakeYAML confirming the emitted Mihomo keys and types (including `anytls` not writing `hpkp` into `client-fingerprint`).
- [ ] Existing decoder regression tests remain green.

## Comments
