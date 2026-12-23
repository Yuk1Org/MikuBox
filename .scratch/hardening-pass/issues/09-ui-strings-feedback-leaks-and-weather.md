# 09: Fix wrong strings, silent failures, dialog leaks, Weather units, and version/link mismatches

Type: task
Status: ready-for-agent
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

- [ ] None of the four wrong string usages remain.
- [ ] `MainActivity.onDestroy()` dismisses both `urlTestProgressDialog` and `countryCodeProgressDialog`.
- [ ] `PerAppProxyActivity.selectProxyAppAuto` reports error on failure and success only on actual success.
- [ ] Shared weather temperature formatting produces exact Fahrenheit values when `isCelsius == false` and Celsius when `true`, verified by test.
- [ ] `SplashActivity` displays `PackageManager` version info and `MainActivity` uses `AppConfig.TG_CHANNEL_URL`.
- [ ] `python3 tools/locale-coverage.py --ci` passes for any added/changed string keys.

## Comments
