package io.github.kanhaiyamisra.jarvis.devicetools

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.StatFs
import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceContextSnapshot
import io.github.kanhaiyamisra.jarvis.hardware.MemoryTelemetry
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

/**
 * Collects 100% offline local Android OS telemetry — zero network calls ever.
 */
class DeviceContextProvider(
    private val context: Context,
    private val offlineOnlyModeProvider: () -> Boolean = { false },
    private val activeBackendProvider: () -> String = { "LOCAL" },
    private val userNameProvider: () -> String = { "" }
) {
    private val appContext: Context = context.applicationContext ?: context

    fun snapshot(
        offlineOnlyMode: Boolean = offlineOnlyModeProvider(),
        activeBackend: String = activeBackendProvider(),
        userName: String = userNameProvider()
    ): DeviceContextSnapshot {
        val now = ZonedDateTime.now()
        val battery = readBatteryState(appContext)
        val cpuTemp = readCpuTempCelsius()
        val memory = MemoryTelemetry.snapshot(appContext)
        val (storageFreeGb, storageTotalGb) = readInternalStorageGb(appContext)
        val networkStatus = if (offlineOnlyMode) {
            "Offline (Airgap)"
        } else {
            readNetworkTransport(appContext)
        }

        return DeviceContextSnapshot(
            date = now.format(DATE_FORMATTER),
            localTime = now.format(TIME_FORMATTER),
            dayOfWeek = now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH),
            timeZone = now.zone.id,
            batteryPercent = battery.percent,
            isCharging = battery.isCharging,
            batteryTempCelsius = battery.tempCelsius,
            cpuTempCelsius = cpuTemp,
            ramAvailableMiB = memory.availableMiB,
            ramTotalMiB = memory.totalMiB,
            storageFreeGb = storageFreeGb,
            storageTotalGb = storageTotalGb,
            networkStatus = networkStatus,
            locale = Locale.getDefault().toLanguageTag(),
            activeBackend = activeBackend.ifBlank { "LOCAL" },
            userName = userName.trim()
        )
    }

    private data class BatteryReading(
        val percent: Int,
        val isCharging: Boolean,
        val tempCelsius: Float?
    )

    private fun readBatteryState(context: Context): BatteryReading {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return BatteryReading(percent = -1, isCharging = false, tempCelsius = null)

        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (level >= 0 && scale > 0) {
            ((level * 100f) / scale).toInt().coerceIn(0, 100)
        } else {
            -1
        }

        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged > 0

        val tempCelsius = if (intent.hasExtra(BatteryManager.EXTRA_TEMPERATURE)) {
            val rawTempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            if (rawTempTenths != Int.MIN_VALUE) {
                (rawTempTenths / 10f).takeIf { it in -40f..120f }
            } else {
                null
            }
        } else {
            null
        }

        return BatteryReading(percent = percent, isCharging = isCharging, tempCelsius = tempCelsius)
    }

    private fun readInternalStorageGb(context: Context): Pair<Double, Double> {
        return runCatching {
            val statFs = StatFs(context.filesDir.absolutePath)
            val freeGb = statFs.availableBytes.toDouble() / GIB_DOUBLE
            val totalGb = statFs.totalBytes.toDouble() / GIB_DOUBLE
            freeGb to totalGb
        }.getOrDefault(0.0 to 0.0)
    }

    private fun readNetworkTransport(context: Context): String {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching "Offline"
            val network = cm.activeNetwork ?: return@runCatching "Offline"
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching "Offline"
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                else -> "Offline"
            }
        }.getOrDefault("Offline")
    }

    companion object {
        private const val GIB_DOUBLE: Double = 1024.0 * 1024.0 * 1024.0
        private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
        private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

        private val PREFERRED_CPU_ZONE_TOKENS = listOf(
            "cpu", "soc", "tsens", "ap", "core", "cluster", "processor", "kryo", "krait", "bcl"
        )
        private val EXCLUDED_ZONE_TOKENS = listOf(
            "battery", "bat", "chg", "charger", "usb", "wireless", "wlc", "skin"
        )

        /**
         * Parses a sysfs thermal zone temperature value into Celsius.
         * Handles millidegrees (> 1000) and rare decidegree vendor readings (> 150) cleanly.
         */
        fun parseThermalReadingCelsius(rawText: String): Float? {
            val numeric = rawText.trim().toFloatOrNull() ?: return null
            if (numeric.isNaN() || numeric.isInfinite()) return null
            val celsius = when {
                abs(numeric) > 1000f -> numeric / 1000f
                abs(numeric) > 150f -> numeric / 10f
                else -> numeric
            }
            return celsius.takeIf { it in 5f..130f }
        }

        /**
         * Best-effort read of `/sys/class/thermal/thermal_zone*` with graceful SELinux fallback to null.
         */
        fun readCpuTempCelsius(thermalRoot: File = File("/sys/class/thermal")): Float? {
            val zones = runCatching {
                thermalRoot.listFiles { file ->
                    file.isDirectory && file.name.startsWith("thermal_zone")
                }?.sortedBy { it.name }
            }.getOrNull() ?: return null

            var preferredMax: Float? = null
            var fallbackMax: Float? = null

            for (zone in zones) {
                val tempFile = File(zone, "temp")
                val reading = runCatching {
                    if (!tempFile.canRead()) return@runCatching null
                    parseThermalReadingCelsius(tempFile.readText())
                }.getOrNull() ?: continue

                val zoneType = runCatching {
                    val typeFile = File(zone, "type")
                    if (typeFile.canRead()) typeFile.readText().trim().lowercase(Locale.ROOT) else ""
                }.getOrDefault("")

                val isExcluded = EXCLUDED_ZONE_TOKENS.any { it in zoneType }
                val isPreferred = PREFERRED_CPU_ZONE_TOKENS.any { it in zoneType }

                if (isPreferred && !isExcluded) {
                    preferredMax = maxOf(preferredMax ?: reading, reading)
                } else if (!isExcluded) {
                    fallbackMax = maxOf(fallbackMax ?: reading, reading)
                }
            }
            return preferredMax ?: fallbackMax
        }
    }
}
