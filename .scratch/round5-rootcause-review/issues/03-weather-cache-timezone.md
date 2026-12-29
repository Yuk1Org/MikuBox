# Ticket 03: Weather cache deserialization, HTTPS vertical slice, timezone consistency

Type: bug
Status: resolved
Spec: `.scratch/round5-rootcause-review/spec.md`
Report: `~/Library/Application Support/orca/agy-sessions/2d45aaa80d60a402478f9cc60fda50cb/brain/08db2000-df20-4986-9662-8b14fec4ac59/scratch/round5/audit_q3_ui_rootcause_tests.md` — F-03, F-07, T-01, T-04 (forecast half)

## Root cause

1. `WeatherCacheEntry` has 15 non-default constructor params, so Kotlin emits no zero-arg constructor; Gson falls back to `Unsafe.allocateInstance`, leaving `= emptyList()` defaults as `null`. `hasAllCacheLists` enumerates 18 fields as a cover that silently regresses when a 19th list is added and ignores other non-null fields.
2. `WeatherForecastActivity` resolves `entry.timezoneId` only in `buildHourlyItems`; `formatTimeOfDay` (sunrise/sunset) and `buildDailyItems` (daily dates/weekdays) still use device default timezone, causing disagreement across DST gaps.
3. `Round5ThemeWeatherTest.kt:311-383` claims `IsHttpsOnly` but never calls `WeatherHelper.getBody("http://...")` and never exercises `ProxyAuthenticator.httpOnlyPreemptiveInterceptor`.

## Required root-cause design

1. Give `WeatherCacheEntry` a real zero-arg constructor (default every field) and add a cache `schemaVersion: Int`, or deserialize through a nullable wire DTO/`TypeAdapter` mapped cleanly via `toCacheEntry(): WeatherCacheEntry?`. Remove `hasAllCacheLists` field enumeration cover. Ensure malformed/partial cache entries are rejected without `null` inside non-null Kotlin `List<T>`.
2. Resolve `val zone = resolveTimeZone(entry.timezoneId)` once in `render()` and pass it into `formatTimeOfDay`, `buildHourlyItems`, and `buildDailyItems` (or use `zone`-scoped formatters throughout).
3. Replace `weatherHelperClientUsesDynamicPortIsHttpsOnlyAndDisablesSslRedirects` with a real vertical test: `getBody("http://...")` returns `null`; a local HTTP/CONNECT test server verifies dynamic `httpPort` from `SettingsManager`, 407 `Proxy-Authorization` challenge handling, and absence of `Proxy-Authorization` inside HTTPS hops / after redirect.
4. Extend the forecast test to assert `buildDailyItems` weekday labels and `formatTimeOfDay` sunrise/sunset under a DST-gap device timezone different from `entry.timezoneId`.

Hidden acceptance cases authored outside the implementing worker.

## Exclusive file ownership

- `app/src/main/java/com/miku/ray/ui/weather/WeatherHelper.kt`
- `app/src/main/java/com/miku/ray/ui/weather/WeatherApiModels.kt`
- `app/src/main/java/com/miku/ray/ui/weather/WeatherForecastActivity.kt`
- `app/src/test/java/com/mikubox/mihomo/Round5ThemeWeatherTest.kt` (weather tests only; slider tests owned by Ticket 02)

Do not touch `proguard-rules.pro`, `WindowBlurUtils.kt`, or `Round5UiLifecycleTest.kt`.

## Verification

`ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.Round5ThemeWeatherTest" --console=plain`

Commit on child branch as `Yuk1Org <admin@yuk1.org>` (author + committer). Do not push or tag. Report `worker_done` with branch, commit, test counts, and revert-sensitivity note.

## Comments

Acceptance re-review of `a818afe` (Standards + Spec axes) passed the production cache, timezone and HTTPS-only implementation; the redo strengthens only the tests in `Round5ThemeWeatherTest.kt` and fixes the one production gap those tests exposed:

1. **Authenticated proxy test never exercised a real 407 retry** — `LocalConnectProxy` now has a `requireChallenge` mode that rejects the first CONNECT attempt with an HTTP 407 (`Proxy-Authenticate: Basic realm="weather-test"`) even if credentials were preemptively attached. `WeatherHelper.buildClient` now ignores OkHttp 4.12's synthetic `OkHttp-Preemptive` probe (which otherwise made `ProxyAuthenticator.basic` preemptively attach credentials before the first CONNECT), so the weather client's real 407 retry path is exercised: `weatherHelperGetBodyOneArgUsesConfiguredProxyPortAndReal407RetryWithoutLeakingIntoHttpsTunnel` asserts `challengeCount == 1`, first CONNECT has no `Proxy-Authorization`, the retried CONNECT carries the expected Basic token, and `origin.sawProxyAuthorization` stays false. `weatherHelperGetBodyOneArgWithoutProxyCredentialsReceives407AndNeverTunnels` covers the uncredentialed 407/failure path. Reverting the synthetic-407 bypass or `ProxyAuthenticator`'s real-CONNECT-407 handling makes the new test fail (`Proxy must accept the retried authenticated CONNECT after the 407 expected:<1> but was:<0>`).
2. **Proxy / HTTPS-hop checks bypassed `WeatherHelper.getBody(url)`** — new 1-arg tests allocate a loopback port, configure `SettingsManager` via `installWeatherSettings` to that exact port, bind `LocalConnectProxy` to it, and call `WeatherHelper.getBody("https://...")` (which must go through `buildClient()` and `SettingsManager.getHttpPort()`). `LocalTlsOrigin` is trusted by the default client through a `@BeforeClass` PKCS12 truststore installed via `javax.net.ssl.*` and restored in `@AfterClass`. The plain-http rejection test remains `getBody("http://...") == null`. Reverting `getBody(url)` to use `baseClient` or `buildClient(httpPort = 0)` fails the new test (`Proxy must have received a CONNECT request`). The HTTPS header-strip test (`weatherHelperStripsCarriedProxyAuthorizationFromHttpsHopInsideTunnel`) calls `buildClient()` from the 1-arg path with a carried `Proxy-Authorization` header and fails if the HTTPS strip branch is reverted; the plain-http -> https redirect check stays on the 2-arg overload because the 1-arg entry deliberately rejects `http://`.
3. **DST-gap daily weekday assertion was not revert-sensitive** — the test now proves the zone-scoped formatting on a boundary date whose weekday differs between the device zone and `entry.timezoneId`: `Pacific/Kiritimati` skipped 1994-12-31, so parsing `1994-12-31` in `America/Los_Angeles` yields Saturday while the entry zone yields Sunday; `buildDailyItems` must return Sunday (`expected:<S[un]> but was:<S[at]>` when `buildDailyItems` is reverted to device-default formatters). It also asserts the DST-gap boundary date/time string shifts for the device zone (`2026-03-08 03:30`) versus the entry zone (`2026-03-08 02:30`). Reverting `WeatherForecastActivity.buildDailyItems` to device-default `SimpleDateFormat`s fails the test.
4. **Scope** — only `app/src/test/java/com/mikubox/mihomo/Round5ThemeWeatherTest.kt`, `app/src/main/java/com/miku/ray/ui/weather/WeatherHelper.kt` (synthetic-407 bypass required to reach the real 407 retry path), and this ticket were modified.

Verification: `:app:testDebugUnitTest --tests "com.mikubox.mihomo.Round5ThemeWeatherTest"` — 21 tests, 0 failures, 0 errors, 0 skipped. Related suites `UiFeedbackAndWeatherTest` (21), `ProxyAuthLeakTest` (6), `MikuRayCryptoAndGroupFileTest` (3) and `VpnGuardsAndAuthTest` (19) also pass.

## Answer

天气缓存解析、预报时区和代理认证经真实请求及跨日期用例验证。`fd563db` 定向测试 21/21 通过，包含实际 407 挑战和重试。 Standards 与 Spec 复核通过，已纳入 [集成验收](../spec.md)。
