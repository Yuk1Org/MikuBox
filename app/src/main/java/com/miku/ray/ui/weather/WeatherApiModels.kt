package com.miku.ray.ui.weather

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName

data class OpenMeteoForecastResponse(
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val timezone: String? = null,
    val current: OpenMeteoCurrent? = null,
    val hourly: OpenMeteoHourly? = null,
    val daily: OpenMeteoDaily? = null
)

data class OpenMeteoCurrent(
    @SerializedName("temperature_2m") val temperature: Double? = null,
    @SerializedName("apparent_temperature") val apparentTemperature: Double = 0.0,
    @SerializedName("relative_humidity_2m") val relativeHumidity: Int = 0,
    @SerializedName("dew_point_2m") val dewPoint: Double = 0.0,
    @SerializedName("weather_code") val weatherCode: Int = 0,
    @SerializedName("wind_speed_10m") val windSpeed: Double = 0.0,
    @SerializedName("wind_direction_10m") val windDirection: Int = 0,
    @SerializedName("pressure_msl") val pressureMsl: Double = 0.0,
    @SerializedName("visibility") val visibility: Double = 0.0,
    @SerializedName("cloud_cover") val cloudCover: Int = 0,
    @SerializedName("wind_gusts_10m") val windGusts: Double = 0.0,
    @SerializedName("is_day") val isDay: Int = 1
)

data class OpenMeteoHourly(
    val time: List<String>? = null,
    @SerializedName("temperature_2m") val temperature: List<Double>? = null,
    @SerializedName("weather_code") val weatherCode: List<Int>? = null,
    @SerializedName("precipitation_probability") val precipitationProbability: List<Int>? = null,
    @SerializedName("is_day") val isDay: List<Int>? = null
)

data class OpenMeteoDaily(
    val time: List<String>? = null,
    @SerializedName("weather_code") val weatherCode: List<Int>? = null,
    @SerializedName("temperature_2m_max") val temperatureMax: List<Double>? = null,
    @SerializedName("temperature_2m_min") val temperatureMin: List<Double>? = null,
    @SerializedName("apparent_temperature_max") val apparentTemperatureMax: List<Double>? = null,
    @SerializedName("apparent_temperature_min") val apparentTemperatureMin: List<Double>? = null,
    @SerializedName("precipitation_probability_max") val precipitationProbabilityMax: List<Int>? = null,
    @SerializedName("precipitation_sum") val precipitationSum: List<Double>? = null,
    @SerializedName("uv_index_max") val uvIndexMax: List<Double>? = null,
    @SerializedName("sunrise") val sunrise: List<String>? = null,
    @SerializedName("sunset") val sunset: List<String>? = null,
    @SerializedName("daylight_duration") val daylightDuration: List<Double>? = null,
    @SerializedName("sunshine_duration") val sunshineDuration: List<Double>? = null
)

data class OpenMeteoGeocodingResponse(
    val results: List<OpenMeteoGeocodingResult>? = null
)

data class OpenMeteoGeocodingResult(
    val name: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val country: String? = null,
    val admin1: String? = null
)

data class OpenMeteoAirQualityResponse(
    val current: OpenMeteoAirQualityCurrent? = null
)

data class OpenMeteoAirQualityCurrent(
    @SerializedName("us_aqi") val usAqi: Int? = null
)

/**
 * Nullable wire model for the cached weather entry. Gson must never allocate
 * [WeatherHelper.WeatherCacheEntry] through [sun.misc.Unsafe] or place null
 * elements into its non-null Kotlin lists, so cache JSON is parsed into this
 * fully-nullable DTO of raw [JsonElement]s and mapped only after every required
 * field is present with the exact JSON type.
 */
internal data class WeatherCacheEntryWire(
    val schemaVersion: JsonElement? = null,
    val latitude: JsonElement? = null,
    val longitude: JsonElement? = null,
    val fetchedAtEpochMs: JsonElement? = null,
    val temperatureCelsius: JsonElement? = null,
    val apparentTemperatureCelsius: JsonElement? = null,
    val relativeHumidity: JsonElement? = null,
    val dewPointCelsius: JsonElement? = null,
    val weatherCode: JsonElement? = null,
    val windSpeedKmh: JsonElement? = null,
    val windDirectionDeg: JsonElement? = null,
    val pressureMsl: JsonElement? = null,
    val visibilityMeters: JsonElement? = null,
    val cloudCoverPercent: JsonElement? = null,
    val windGustsKmh: JsonElement? = null,
    val isDay: JsonElement? = null,
    val hourlyTimeIso: JsonElement? = null,
    val hourlyTemperatureCelsius: JsonElement? = null,
    val hourlyWeatherCode: JsonElement? = null,
    val hourlyPrecipitationProbability: JsonElement? = null,
    val hourlyIsDay: JsonElement? = null,
    val dailyDateIso: JsonElement? = null,
    val dailyWeatherCode: JsonElement? = null,
    val dailyTemperatureMaxCelsius: JsonElement? = null,
    val dailyTemperatureMinCelsius: JsonElement? = null,
    val dailyPrecipitationProbabilityMax: JsonElement? = null,
    val dailyApparentTemperatureMaxCelsius: JsonElement? = null,
    val dailyApparentTemperatureMinCelsius: JsonElement? = null,
    val dailyPrecipitationSumMm: JsonElement? = null,
    val dailyUvIndexMax: JsonElement? = null,
    val dailySunriseIso: JsonElement? = null,
    val dailySunsetIso: JsonElement? = null,
    val dailyDaylightDurationSeconds: JsonElement? = null,
    val dailySunshineDurationSeconds: JsonElement? = null,
    val airQualityIndex: JsonElement? = null,
    val timezoneId: JsonElement? = null,
) {
    fun toCacheEntry(): WeatherHelper.WeatherCacheEntry? {
        val version = schemaVersion.strictInt() ?: return null
        if (version != WeatherHelper.WeatherCacheEntry.CURRENT_SCHEMA_VERSION) return null
        val optionalAqi = when {
            airQualityIndex == null || airQualityIndex.isJsonNull -> null
            else -> airQualityIndex.strictInt() ?: return null
        }
        val optionalTimezone = when {
            timezoneId == null || timezoneId.isJsonNull -> null
            else -> timezoneId.strictString() ?: return null
        }
        return WeatherHelper.WeatherCacheEntry(
            latitude = latitude.strictDouble() ?: return null,
            longitude = longitude.strictDouble() ?: return null,
            fetchedAtEpochMs = fetchedAtEpochMs.strictLong() ?: return null,
            temperatureCelsius = temperatureCelsius.strictDouble() ?: return null,
            apparentTemperatureCelsius = apparentTemperatureCelsius.strictDouble() ?: return null,
            relativeHumidity = relativeHumidity.strictInt() ?: return null,
            dewPointCelsius = dewPointCelsius.strictDouble() ?: return null,
            weatherCode = weatherCode.strictInt() ?: return null,
            windSpeedKmh = windSpeedKmh.strictDouble() ?: return null,
            windDirectionDeg = windDirectionDeg.strictInt() ?: return null,
            pressureMsl = pressureMsl.strictDouble() ?: return null,
            visibilityMeters = visibilityMeters.strictDouble() ?: return null,
            cloudCoverPercent = cloudCoverPercent.strictInt() ?: return null,
            windGustsKmh = windGustsKmh.strictDouble() ?: return null,
            isDay = isDay.strictBoolean() ?: return null,
            hourlyTimeIso = hourlyTimeIso.strictStringList() ?: return null,
            hourlyTemperatureCelsius = hourlyTemperatureCelsius.strictDoubleList() ?: return null,
            hourlyWeatherCode = hourlyWeatherCode.strictIntList() ?: return null,
            hourlyPrecipitationProbability = hourlyPrecipitationProbability.strictIntList() ?: return null,
            hourlyIsDay = hourlyIsDay.strictIntList() ?: return null,
            dailyDateIso = dailyDateIso.strictStringList() ?: return null,
            dailyWeatherCode = dailyWeatherCode.strictIntList() ?: return null,
            dailyTemperatureMaxCelsius = dailyTemperatureMaxCelsius.strictDoubleList() ?: return null,
            dailyTemperatureMinCelsius = dailyTemperatureMinCelsius.strictDoubleList() ?: return null,
            dailyPrecipitationProbabilityMax = dailyPrecipitationProbabilityMax.strictIntList() ?: return null,
            dailyApparentTemperatureMaxCelsius = dailyApparentTemperatureMaxCelsius.strictDoubleList() ?: return null,
            dailyApparentTemperatureMinCelsius = dailyApparentTemperatureMinCelsius.strictDoubleList() ?: return null,
            dailyPrecipitationSumMm = dailyPrecipitationSumMm.strictDoubleList() ?: return null,
            dailyUvIndexMax = dailyUvIndexMax.strictDoubleList() ?: return null,
            dailySunriseIso = dailySunriseIso.strictStringList() ?: return null,
            dailySunsetIso = dailySunsetIso.strictStringList() ?: return null,
            dailyDaylightDurationSeconds = dailyDaylightDurationSeconds.strictDoubleList() ?: return null,
            dailySunshineDurationSeconds = dailySunshineDurationSeconds.strictDoubleList() ?: return null,
            airQualityIndex = optionalAqi,
            timezoneId = optionalTimezone,
            schemaVersion = version,
        )
    }
}

private fun JsonElement?.strictString(): String? =
    if (this != null && isJsonPrimitive && asJsonPrimitive.isString) asString else null

private fun JsonElement?.strictBoolean(): Boolean? =
    if (this != null && isJsonPrimitive && asJsonPrimitive.isBoolean) asBoolean else null

private fun JsonElement?.strictDouble(): Double? {
    if (this == null || !isJsonPrimitive || !asJsonPrimitive.isNumber) return null
    val value = try {
        asDouble
    } catch (_: Exception) {
        return null
    }
    return value.takeIf { it.isFinite() }
}

private fun JsonElement?.strictInt(): Int? {
    if (this == null || !isJsonPrimitive || !asJsonPrimitive.isNumber) return null
    return try {
        asString.toIntOrNull()
    } catch (_: Exception) {
        null
    }
}

private fun JsonElement?.strictLong(): Long? {
    if (this == null || !isJsonPrimitive || !asJsonPrimitive.isNumber) return null
    return try {
        asString.toLongOrNull()
    } catch (_: Exception) {
        null
    }
}

private fun JsonElement?.strictArray(): JsonArray? =
    if (this != null && isJsonArray) asJsonArray else null

private fun JsonElement?.strictStringList(): List<String>? {
    val array = strictArray() ?: return null
    val result = ArrayList<String>(array.size())
    for (element in array) {
        result.add(element.strictString() ?: return null)
    }
    return result
}

private fun JsonElement?.strictDoubleList(): List<Double>? {
    val array = strictArray() ?: return null
    val result = ArrayList<Double>(array.size())
    for (element in array) {
        result.add(element.strictDouble() ?: return null)
    }
    return result
}

private fun JsonElement?.strictIntList(): List<Int>? {
    val array = strictArray() ?: return null
    val result = ArrayList<Int>(array.size())
    for (element in array) {
        result.add(element.strictInt() ?: return null)
    }
    return result
}
