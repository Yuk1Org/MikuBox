# 33: Do not replay proxy credentials to an HTTPS origin's 407

Type: task
Status: resolved
Blocked by: none

## What to build

Several OkHttp clients install a `proxyAuthenticator` that retries every 407
response. OkHttp only calls a proxy authenticator for a 407 received during a
proxy CONNECT; after an authenticated HTTPS tunnel is established, a 407 from
the origin server is still passed to the same authenticator. The request is
then retried with `Proxy-Authorization` inside the TLS tunnel, leaking the
local proxy credentials to the remote origin.

The affected clients are the native subscription updater, the core bridge's
current-node delay probe, the exit-IP speedtest probe, and `HttpUtil`'s
proxy-aware requests. Apply one shared rule to all of them: only a 407 for a
`CONNECT` request may receive the proxy credential, and never retry a request
that already carries it.

## Acceptance criteria

- [x] A 407 from an HTTPS origin after a successful authenticated CONNECT does not receive `Proxy-Authorization`.
- [x] An authenticated CONNECT 407 still retries with UTF-8 Basic credentials.
- [x] Non-CONNECT requests are never given proxy credentials by the authenticator.
- [x] Existing proxied subscription, delay-probe, and exit-IP tests remain green.

## Answer

- RED: `ProxyAuthLeakTest.origin407OnAuthenticatedHttpsTunnelMustNotReceiveProxyCredentials`
  failed with `Proxy-Authorization must not be replayed to the HTTPS origin server`
  (`/tmp/ticket-33-red2.log`).
- GREEN: `ProxyAuthLeakTest` plus the existing `VpnGuardsAndAuthTest` proxied
  subscription/current-node-delay/exit-IP cases passed after introducing
  `ProxyAuthenticator.basic()` (`/tmp/ticket-33-green4.log`).
- All four clients now delegate to the shared authenticator, which returns
  `null` unless `response.request.method == "CONNECT"` and the request has no
  existing `Proxy-Authorization`.
