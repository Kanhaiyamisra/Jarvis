package io.github.kanhaiyamisra.jarvis.devicetools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit

@Serializable
data class WeatherReport(
    val locationName: String,
    val country: String? = null,
    val latitude: Double,
    val longitude: Double,
    val temperatureCelsius: Double,
    val relativeHumidityPercent: Int,
    val weatherCode: Int,
    val condition: String,
    val windSpeedKmh: Double
) {
    fun toSummaryLine(): String {
        val place = if (!country.isNullOrBlank()) "$locationName, $country" else locationName
        return String.format(
            Locale.ROOT,
            "%s: %.1f°C, %s, humidity %d%%, wind %.1f km/h.",
            place,
            temperatureCelsius,
            condition,
            relativeHumidityPercent,
            windSpeedKmh
        )
    }
}

sealed interface WeatherLookupResult {
    data class Success(val report: WeatherReport) : WeatherLookupResult
    data class BlockedOffline(val reason: String) : WeatherLookupResult
    data class Failure(val reason: String) : WeatherLookupResult
}

/**
 * Free, zero-API-key Open-Meteo weather client.
 * Strictly refuses all network access when `offlineOnlyMode == true`.
 */
class OpenMeteoWeatherClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val offlineOnlyModeProvider: () -> Boolean = { false },
    private val geocodingBaseUrl: String = DEFAULT_GEOCODING_URL,
    private val forecastBaseUrl: String = DEFAULT_FORECAST_URL
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun getWeather(
        location: String,
        offlineOnlyMode: Boolean = offlineOnlyModeProvider()
    ): WeatherLookupResult {
        if (offlineOnlyMode) {
            return WeatherLookupResult.BlockedOffline(
                "Weather lookup blocked because Offline-Only (Airgap) mode is enabled."
            )
        }

        val query = location.trim()
        if (query.isEmpty()) {
            return WeatherLookupResult.Failure("Please specify a city or latitude,longitude coordinates.")
        }

        return withContext(Dispatchers.IO) {
            val coordsMatch = COORDS_REGEX.matchEntire(query)
            val resolvedPlace = if (coordsMatch != null) {
                val lat = coordsMatch.groupValues[1].toDoubleOrNull()
                val lon = coordsMatch.groupValues[2].toDoubleOrNull()
                if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                    return@withContext WeatherLookupResult.Failure("Invalid coordinates: $query")
                }
                ResolvedPlace(name = "%.4f, %.4f".format(Locale.ROOT, lat, lon), country = null, lat = lat, lon = lon)
            } else {
                when (val geo = geocode(query)) {
                    is GeoOutcome.Found -> geo.place
                    is GeoOutcome.Error -> return@withContext WeatherLookupResult.Failure(geo.message)
                }
            }

            fetchForecast(resolvedPlace)
        }
    }

    private fun geocode(city: String): GeoOutcome {
        val encoded = URLEncoder.encode(city, StandardCharsets.UTF_8.name())
        val url = "$geocodingBaseUrl?name=$encoded&count=1&language=en&format=json"
        val request = Request.Builder().url(url).get().build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@runCatching GeoOutcome.Error("Geocoding failed with HTTP ${response.code}.")
                }
                val body = response.body?.string().orEmpty()
                val parsed = json.decodeFromString<GeocodingResponse>(body)
                val first = parsed.results.firstOrNull()
                    ?: return@runCatching GeoOutcome.Error("No location found matching '$city'.")
                GeoOutcome.Found(
                    ResolvedPlace(
                        name = first.name,
                        country = first.country,
                        lat = first.latitude,
                        lon = first.longitude
                    )
                )
            }
        }.getOrElse { err ->
            GeoOutcome.Error("Weather geocoding unavailable: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    private fun fetchForecast(place: ResolvedPlace): WeatherLookupResult {
        val latStr = "%.6f".format(Locale.ROOT, place.lat)
        val lonStr = "%.6f".format(Locale.ROOT, place.lon)
        val url = "$forecastBaseUrl?latitude=$latStr&longitude=$lonStr" +
            "&current=temperature_2m,relative_humidity_2m,weather_code,wind_speed_10m"
        val request = Request.Builder().url(url).get().build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@runCatching WeatherLookupResult.Failure("Forecast failed with HTTP ${response.code}.")
                }
                val body = response.body?.string().orEmpty()
                val parsed = json.decodeFromString<ForecastResponse>(body)
                val current = parsed.current
                    ?: return@runCatching WeatherLookupResult.Failure("Open-Meteo returned no current conditions.")
                WeatherLookupResult.Success(
                    WeatherReport(
                        locationName = place.name,
                        country = place.country,
                        latitude = place.lat,
                        longitude = place.lon,
                        temperatureCelsius = current.temperature2m,
                        relativeHumidityPercent = current.relativeHumidity2m,
                        weatherCode = current.weatherCode,
                        condition = describeWmoCode(current.weatherCode),
                        windSpeedKmh = current.windSpeed10m
                    )
                )
            }
        }.getOrElse { err ->
            WeatherLookupResult.Failure("Weather lookup failed: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    private data class ResolvedPlace(
        val name: String,
        val country: String?,
        val lat: Double,
        val lon: Double
    )

    private sealed interface GeoOutcome {
        data class Found(val place: ResolvedPlace) : GeoOutcome
        data class Error(val message: String) : GeoOutcome
    }

    @Serializable
    private data class GeocodingResponse(
        val results: List<GeocodingResult> = emptyList()
    )

    @Serializable
    private data class GeocodingResult(
        val name: String,
        val latitude: Double,
        val longitude: Double,
        val country: String? = null
    )

    @Serializable
    private data class ForecastResponse(
        val current: CurrentConditions? = null
    )

    @Serializable
    private data class CurrentConditions(
        @SerialName("temperature_2m") val temperature2m: Double,
        @SerialName("relative_humidity_2m") val relativeHumidity2m: Int,
        @SerialName("weather_code") val weatherCode: Int,
        @SerialName("wind_speed_10m") val windSpeed10m: Double
    )

    companion object {
        const val DEFAULT_GEOCODING_URL = "https://geocoding-api.open-meteo.com/v1/search"
        const val DEFAULT_FORECAST_URL = "https://api.open-meteo.com/v1/forecast"

        private val COORDS_REGEX = Regex("""^\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*$""")

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()

        fun describeWmoCode(code: Int): String = when (code) {
            0 -> "Clear sky"
            1 -> "Mainly clear"
            2 -> "Partly cloudy"
            3 -> "Overcast"
            45, 48 -> "Fog"
            51, 53, 55 -> "Drizzle"
            56, 57 -> "Freezing drizzle"
            61, 63, 65 -> "Rain"
            66, 67 -> "Freezing rain"
            71, 73, 75 -> "Snowfall"
            77 -> "Snow grains"
            80, 81, 82 -> "Rain showers"
            85, 86 -> "Snow showers"
            95 -> "Thunderstorm"
            96, 99 -> "Thunderstorm with hail"
            else -> "Conditions code $code"
        }
    }
}
