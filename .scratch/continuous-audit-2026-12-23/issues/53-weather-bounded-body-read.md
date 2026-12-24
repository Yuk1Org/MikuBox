# 53: Bound WeatherHelper HTTP response reads

Type: task
Status: resolved
Blocked by: none

## What to build

`WeatherHelper.getBody()` calls `resp.body?.string()` without any size limit.
Open-Meteo forecast, air-quality, and geocoding JSON responses are only a few
KiB, so a captive portal or misbehaving proxy returning an oversized body can
exhaust app memory.

Reuse `HttpUtil.readBodyUtf8Bounded()` with a 2 MiB limit in
`WeatherHelper.getBody()`, returning `null` on `IOException` so callers treat
oversized replies as failed fetches.

## Acceptance criteria

- [x] `WeatherHelper.getBody()` stops reading responses exceeding 2 MiB and returns `null`.
- [x] Normal JSON responses under 2 MiB are still returned intact.
- [x] `UiFeedbackAndWeatherTest` passes.

## Answer

- RED: `UiFeedbackAndWeatherTest.weatherGetBodyStopsReadingPastTwoMib` buffered
  the entire 2.25 MiB synthetic response instead of aborting at 2 MiB.
- GREEN: Updated `WeatherHelper.getBody()` to reuse
  `HttpUtil.readBodyUtf8Bounded(resp.body, WEATHER_RESPONSE_MAX_BYTES)` (2 MiB)
  and return `null` on `IOException`. `UiFeedbackAndWeatherTest` passed.
