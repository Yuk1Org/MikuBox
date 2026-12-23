# 02: Deduplicate proxy names and achieve full protocol/YAML symmetry in subscription decoding

Type: task
Status: resolved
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

- [x] Decoding colliding links produces distinct names (`US`, `US 2`, `US 3`) and valid SnakeYAML with no duplicate proxy names in `proxies` or `proxy-groups`.
- [x] Passwords/UUIDs/short-ids equal to `"123456"` or `"true"` or containing `\n`/`\r`/C1 controls/non-characters/unpaired surrogates serialize safely while genuine typed fields remain properly typed.
- [x] URL-safe Base64 payloads containing `-`/`_` (padded and unpadded) decode into proxies.
- [x] Each protocol has independent vertical-slice assertions via `toMihomoConfig` parsed back with SnakeYAML confirming Mihomo keys and types (including `anytls` separating `hpkp` vs `fp`, flat dotted `plugin-opts` keys, YAML 1.1 keyword keys quoted, `vmess` `mkcp`/`mkcp-opts.header`, `vmess` JSON null guards & port validation, `vless`/`trojan` unsupported transports dropped).
- [x] Existing decoder regression tests remain green (`RegressionTest` `anytlsLinksImportFromABase64Subscription` updated from `&hpkp=chrome` to `&fp=chrome` per coordinator decision).

## Comments

- Spec review: PASS. Standards review caught 2 Blockers (`ProxyYaml.insert()` dotted-key crash/injection via untrusted `plugin-opts`, and `kcp-opts`/`header-type` vs official Mihomo `mkcp`/`mkcp-opts.header` schema) plus YAML 1.1 keyword keys, C1/non-char escaping, leading-zero octal integers, and `vmess` JSON `null` coercion. All resolved in `cbfb0e0`.

## Answer

Merged anonymously into `chore/setup-agent-skills` at `80a9ecd` (commits `4d8634b` + `cbfb0e0`, both `Yuk1Org <admin@yuk1.org>`).
Verified green after merge: `./gradlew :app:testDebugUnitTest --console=plain` (`BUILD SUCCESSFUL in 8s`, including `SubscriptionDecoderTest` 18/18) and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`).
