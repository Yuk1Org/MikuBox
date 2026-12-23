# 09: Fix wrong strings, silent failures, dialog leaks, Weather units, and version/link mismatches

Type: task
Status: resolved
Blocked by: 05

## What to build

Resolve the remaining UI correctness and UX defects found during the audit:

- Replace wrong copied strings:
  - No-server-selected feedback in `MainActivity` (`startV2Ray`, `locateSelectedServer`) and `GroupServerFragment` (`scrollToSelectedServer`) currently shows `title_file_chooser`.
  - Clipboard config copy feedback in `MainActivity` (`share_clipboard`, `share_full_clipboard`) currently shows `menu_item_export_proxy_app`.
  - Empty URL validation in `SubEditActivity` currently shows `empty_subscription_list_title`.
  - `SubSettingActivity.confirmRemove(id, name)` ignores `name` instead of displaying it as the dialog title.
- Dismiss `countryCodeProgressDialog` in `MainActivity.onDestroy()` to prevent `WindowLeaked`.
- Add visible error feedback instead of silent catch/return in `MainActivity.readContentFromUri`, `MainActivity.share_qrcode`, `MainActivity.togglePinSelected`, `TaskerActivity.confirmFinish`, `BannerSettingsActivity`, and `AboutUpdateActivity` crop/save failures.
- Fix `PerAppProxyActivity.selectProxyAppAuto` so it only shows `toast_success` when fetching/applying actually succeeded (and shows an error otherwise).
- Honor `WeatherHelper.isCelsius()` consistently across `WeatherForecastActivity`, `WeatherHourlyAdapter`, and `WeatherDailyAdapter` via a shared formatter.
- Read live app version from `PackageManager` in `SplashActivity` instead of static `resValue` constants, and replace the hardcoded upstream Telegram URL in `MainActivity.showTestBuildInfoIfNeeded` with `AppConfig.TG_CHANNEL_URL`.

## Acceptance criteria

- [x] None of the four wrong string usages remain (plus `sub_url_blank` and `import_file_empty_or_unreadable` added across all 4 locales).
- [x] `MainActivity.onDestroy()` dismisses both `urlTestProgressDialog` and `countryCodeProgressDialog`.
- [x] `PerAppProxyActivity.selectProxyAppAuto` computes matches before clearing, reports error on failure, and shows success only on actual success.
- [x] Shared `WeatherHelper.formatTemperature` keeps `Double` end-to-end across `WeatherForecastActivity`, `WeatherHourlyAdapter`, and `WeatherDailyAdapter` (eliminating Fahrenheit double-rounding on `20.4°C`/`15.4°C` -> `69°`/`60°`) and defaults `getTemperatureString()` to `isCelsius()`.
- [x] `SplashActivity` displays live `PackageManager` version info and `MainActivity` uses `AppConfig.TG_CHANNEL_URL`.
- [x] `BannerSettingsActivity`/`AboutUpdateActivity` save banners atomically with `deleteOldFile` after `encodeSettings`, rethrow `CancellationException`, and guard UI updates on `isUiAlive()`; `MainActivity.readContentFromUri` reuses hoisted `AppConfig.MAX_SUBSCRIPTION_BYTES` and avoids exposing raw exception messages.
- [x] `python3 tools/locale-coverage.py --ci` passes (`locale coverage OK`, `mikuray-ui` 1298 keys).

## Comments

- Spec review caught Fahrenheit double-rounding (`20.4°C` -> `69°` header vs `68°` daily row). Standards review flagged `deleteOldFile` before `encodeSettings`, non-atomic banner save, swallowed `CancellationException`, duplicate 16 MiB constant, raw `e.message`, and `PerAppProxyActivity` clearing before matching. All resolved in `7cd7534`.

## Answer

Merged anonymously into `chore/setup-agent-skills` at `6c0b616` (commits `6d075fe` + `7cd7534`, both `Yuk1Org <admin@yuk1.org>`).
Verified green after merge alongside all 10 tickets: `./gradlew :app:testDebugUnitTest :app:lintDebug --console=plain` (`BUILD SUCCESSFUL in 2m 6s`, **142/142 tests passing** across 10 test classes, including `UiFeedbackAndWeatherTest` 12/12) and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`).
