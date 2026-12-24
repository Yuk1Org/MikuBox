# 50: Enforce redirect scheme checks and response size bounds in HttpUtil

Type: task
Status: resolved
Blocked by: none

## What to build

`MihomoSubscriptionUpdater.fetch()` already rejects `https://` → `http://`
downgrade redirects, non-`http`/`https` redirect targets, and response bodies
exceeding `AppConfig.MAX_SUBSCRIPTION_BYTES` (16 MiB).

`HttpUtil.getUrlContentResponseWithUserAgent()` (used by `AngConfigManager` for
subscription downloads) and `HttpUtil.getUrlContent()` still:

1. Follow `https://` → `http://` downgrade redirects (sending `X-HWID` and
   custom subscription headers in plaintext over HTTP).
2. Attempt non-`http`/`https` redirect targets instead of rejecting them with
   an `IOException`.
3. Call `response.body?.string()` with no size limit, allowing oversized
   responses to exhaust memory.

Add scheme validation (rejecting non-`http`/`https` and `https` → `http`
downgrades) and streaming response size bounding at
`AppConfig.MAX_SUBSCRIPTION_BYTES` in `HttpUtil.getUrlContentResponseWithUserAgent()`
and `HttpUtil.getUrlContent()`.

## Acceptance criteria

- [x] `HttpUtil.getUrlContentResponseWithUserAgent()` rejects `https://` → `http://` downgrade redirects with an `IOException`.
- [x] `HttpUtil.getUrlContentResponseWithUserAgent()` rejects non-`http`/`https` redirect schemes (e.g. `file://`) with an `IOException`.
- [x] `HttpUtil.getUrlContentResponseWithUserAgent()` rejects response bodies exceeding `AppConfig.MAX_SUBSCRIPTION_BYTES` without buffering the whole body.
- [x] `HttpUtil.getUrlContent()` rejects response bodies exceeding `AppConfig.MAX_SUBSCRIPTION_BYTES` (returning `null`) without buffering the whole body.
- [x] Existing `ProxyAuthLeakTest` and `VpnGuardsAndAuthTest` tests remain green.

## Answer

- RED: `HttpUtilSecurityTest` reproduced all three gaps:
  `getUrlContentResponseWithUserAgent` followed `https://` → `http://`
  downgrades, threw `IllegalArgumentException` instead of `IOException` for
  `file://` redirects, and both `getUrlContentResponseWithUserAgent` and
  `getUrlContent` read past `AppConfig.MAX_SUBSCRIPTION_BYTES`.
- GREEN: Added `validateRedirectTarget()` and `readBodyUtf8Bounded()` in
  `HttpUtil`. `HttpUtilSecurityTest`, `ProxyAuthLeakTest`, and
  `VpnGuardsAndAuthTest` passed.
