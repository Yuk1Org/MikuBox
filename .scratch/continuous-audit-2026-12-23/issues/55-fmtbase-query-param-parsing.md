# 55: Handle valueless flags and `=` inside values in FmtBase.getQueryParam

Type: task
Status: resolved
Blocked by: none

## What to build

`FmtBase.getQueryParam(uri)` splits each query parameter with
`it.split("=").let { (k, v) -> ... }`, which:

1. Throws `IndexOutOfBoundsException` on any valueless query flag (such as
   `?security=tls&insecure`) or trailing/empty `&` segment.
2. Silently truncates parameter values containing `=` (such as Base64-padded
   WireGuard `publickey=...=` or `extra=a=b`).

Split on the first `=` only, skip empty segments, and map valueless keys to `""`.

## Acceptance criteria

- [x] Valueless query parameters (e.g. `flag`) map to `""` without throwing.
- [x] Empty segments (e.g. trailing `&` or `&&`) are skipped without throwing.
- [x] Query values containing `=` (e.g. `publickey=abc123=`, `extra=a=b`) are preserved intact.
- [x] `FmtParsingRegressionTest` passes.

## Answer

- RED: `FmtParsingRegressionTest.fmtBaseGetQueryParamHandlesFlagsEmptySegmentsAndEmbeddedEquals`
  threw `IndexOutOfBoundsException: Index: 1, Size: 1`.
- GREEN: Updated `FmtBase.getQueryParam()` to filter empty segments and split
  on the first `=` only (mapping valueless flags to `""`).
  `FmtParsingRegressionTest` and `SubscriptionDecoderTest` passed.
