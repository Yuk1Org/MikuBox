# 65: Check parsed host instead of substring for loopback in Utils.isValidSubUrl

Type: task
Status: resolved
Blocked by: none

## What to build

`Utils.isValidSubUrl()` checks `if (value.contains(LOOPBACK)) return true`
for `http://` URLs. Any remote plaintext HTTP URL that mentions `127.0.0.1` in
a query parameter, path, or subdomain prefix (e.g.
`http://evil.example/sub?ref=127.0.0.1` or `http://127.0.0.1.evil.example/sub`)
bypasses the HTTPS/private-network restriction used by `AngConfigManager`.

Parse the URI and compare the actual host against loopback (`127.0.0.1`,
`::1` / `[::1]`, or `localhost`).

## Acceptance criteria

- [x] `http://evil.example/sub?ref=127.0.0.1` and `http://127.0.0.1.evil.example/sub` return `false`.
- [x] `http://127.0.0.1:8080/sub`, `http://localhost:8080/sub`, `http://[::1]:8080/sub`, `http://192.168.1.1/sub`, and `https://example.com/sub` return `true`.
- [x] `UtilsValidationTest` passes.

## Answer

- RED: `UtilsValidationTest.isValidSubUrlChecksActualLoopbackHostInsteadOfSubstring`
  returned `true` for `http://evil.example/sub?ref=127.0.0.1`.
- GREEN: Updated `Utils.isValidSubUrl()` to compare the parsed URI host against
  `LOOPBACK`, `::1`, and `localhost` instead of substring matching.
  `UtilsValidationTest` passed.
