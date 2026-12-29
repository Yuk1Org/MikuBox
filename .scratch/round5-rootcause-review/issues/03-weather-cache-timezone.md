# Ticket 03: Weather cache deserialization, HTTPS vertical slice, timezone consistency

Type: bug
Status: claimed
Spec: `.scratch/round5-rootcause-review/spec.md`
Report: `/Users/hill/Library/Application Support/orca/agy-sessions/2d45aaa80d60a402478f9cc60fda50cb/brain/08db2000-df20-4986-9662-8b14fec4ac59/scratch/round5/audit_q3_ui_rootcause_tests.md` — F-03, F-07, T-01, T-04 (forecast half)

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
