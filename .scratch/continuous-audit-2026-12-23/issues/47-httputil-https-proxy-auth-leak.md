# 47: Do not send preemptive Proxy-Authorization to HTTPS origins in HttpUtil

Type: task
Status: resolved
Blocked by: none

## What to build

`MihomoSubscriptionUpdater`, `MikuRayCoreBridge`, and `SpeedtestManager` only
attach preemptive `Proxy-Authorization` headers on plain `http://` requests,
because on `https://` requests OkHttp forwards request headers inside the TLS
tunnel directly to the origin server. `HttpUtil.getUrlContent`,
`HttpUtil.getUrlContentResponseWithUserAgent`, and `HttpUtil.downloadToFile`
still attach `Proxy-Authorization` unconditionally whenever proxy credentials
are configured, leaking local proxy credentials to HTTPS origins (both directly
and across `http://` → `https://` redirects).

Apply the same plain-HTTP-only rule in `HttpUtil` via a shared network
interceptor (removing `Proxy-Authorization` on HTTPS hops and attaching it only
on plain HTTP hops), while `ProxyAuthenticator.basic()` continues to answer
`CONNECT` 407 challenges.

## Acceptance criteria

- [x] `HttpUtil.getUrlContent` does not send `Proxy-Authorization` to an HTTPS origin over an authenticated CONNECT proxy.
- [x] `HttpUtil.getUrlContent` does not send `Proxy-Authorization` to an HTTPS origin after an `http://` → `https://` redirect.
- [x] `HttpUtil.getUrlContentResponseWithUserAgent` does not send `Proxy-Authorization` to an HTTPS origin over an authenticated CONNECT proxy.
- [x] `HttpUtil.downloadToFile` does not send `Proxy-Authorization` to an HTTPS origin over an authenticated CONNECT proxy.
- [x] Plain `http://` requests through an authenticated proxy still send `Proxy-Authorization` to the proxy.
- [x] `ProxyAuthLeakTest` and related proxy tests pass.

## Answer

- RED: `ProxyAuthLeakTest.httpUtilMustNotSendProxyAuthorizationToHttpsOrigin`
  failed with `Proxy-Authorization leaked to HTTPS origin on: [/get, /ua, /dl]`,
  and `httpUtilDropsProxyAuthorizationOnHttpToHttpsRedirectAndKeepsItOnPlainHttp`
  failed because the header was forwarded to the HTTPS origin after a 302
  redirect.
- GREEN: Removed the duplicated unconditional `Proxy-Authorization` headers
  from `getUrlContent`, `getUrlContentResponseWithUserAgent`, and
  `downloadToFile`, and added a network interceptor in
  `HttpUtil.buildOkHttpClient` that strips `Proxy-Authorization` on HTTPS hops
  and attaches UTF-8 Basic auth only on plain HTTP hops. `ProxyAuthLeakTest`
  and `VpnGuardsAndAuthTest` passed.
