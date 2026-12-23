# 25: Correct theme-import defaults and invalidate weather cache

Type: task
Status: resolved
Blocked by: none

## What to build

`ThemeShareManager.defaultFloatValue()` omits `PREF_PARTICLES_SPEED_FACTOR` and
`PREF_WEATHER_CUSTOM_LOCATION_LAT`, and maps `PREF_WEATHER_CUSTOM_LOCATION_LON`
to `PARTICLES_SPEED_FACTOR_DEFAULT`. Importing any theme that omits those float
settings therefore writes `0f` for particle speed and `1f` for longitude. If the
existing weather location raw cache matches the imported location text,
`WeatherHelper.resolveCustomLocation()` trusts the corrupted coordinates and
uses `(0, 1)`.

Use the real UI defaults for missing theme settings, and clear the weather
location coordinate cache whenever theme import rewrites location settings so
the next weather lookup re-resolves them.

## Acceptance criteria

- [x] A theme omitting particle settings resets particle speed to its real default (`1f`), not `0f`.
- [x] A theme omitting weather coordinates resets both latitude and longitude to `0f`, not `1f`.
- [x] Existing weather raw-location cache is invalidated by theme import so stale coordinates are not reused.
- [x] Explicitly supplied particle and weather values still import unchanged.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.BoundedThemeImportTest.themeOmittedFloatSettingsUseRealDefaultsAndInvalidateWeatherCache' --no-daemon --console=plain`
  → `Particle speed must reset to its real default expected:<1.0> but was:<0.0>` (`/tmp/ticket-25-red.log`).
- GREEN: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.BoundedThemeImportTest' --no-daemon --console=plain` → BUILD SUCCESSFUL (`/tmp/ticket-25-green.log`).
- Implementation: `ThemeShareManager.defaultFloatValue()` now maps `PREF_PARTICLES_SPEED_FACTOR` to `PARTICLES_SPEED_FACTOR_DEFAULT` and both weather coordinates to `0f`; successful theme import clears `PREF_WEATHER_CUSTOM_LOCATION_RAW_CACHED` so `WeatherHelper` re-resolves coordinates instead of trusting stale cache.
