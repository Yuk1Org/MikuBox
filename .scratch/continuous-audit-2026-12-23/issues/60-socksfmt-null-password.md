# 60: Avoid encoding literal "null" password in SocksFmt.toUri

Type: task
Status: resolved
Blocked by: none

## What to build

`SocksFmt.toUri()` formats credentials as `"${config.username}:${config.password}"`.
When a user saves a SOCKS or HTTP profile with a username and no password
(`config.password == null`), `SocksFmt.toUri()` emits `user:null` — saving the
literal string `"null"` as the password into the Mihomo profile via
`MikuProfileFormSaver`.

Use `config.password.orEmpty()` (and check `ShadowsocksFmt.toUri()` for the
same pattern with `config.method.orEmpty()` / `config.password.orEmpty()`).

## Acceptance criteria

- [x] `SocksFmt.toUri()` with `username = "alice"` and `password = null` encodes `"alice:"` rather than `"alice:null"`.
- [x] `SocksFmt.toUri()` with `username = "alice"` and `password = "pw"` still encodes `"alice:pw"`.
- [x] `FmtParsingRegressionTest` passes.

## Answer

- RED: `FmtParsingRegressionTest.socksFmtToUriDoesNotEncodeNullPasswordAsLiteralNull`
  failed with `expected:<alice:[]> but was:<alice:[null]>`.
- GREEN: Updated `SocksFmt.toUri()` to use `config.password.orEmpty()`.
  `FmtParsingRegressionTest` passed.
