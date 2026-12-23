package io.github.kanhaiyamisra.jarvis.common.contracts

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class DeviceContextSnapshot(
    val date: String,
    val localTime: String,
    val dayOfWeek: String,
    val timeZone: String,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val batteryTempCelsius: Float?,
    val cpuTempCelsius: Float?,
    val ramAvailableMiB: Long,
    val ramTotalMiB: Long,
    val storageFreeGb: Double,
    val storageTotalGb: Double,
    val networkStatus: String,
    val locale: String,
    val activeBackend: String,
    val userName: String = ""
) {
    fun toCompactContextLine(): String = buildString {
        append("[Local Device Context — Offline OS Telemetry] ")
        append("Date: $dayOfWeek, $date | Time: $localTime ($timeZone) | ")
        append("Battery: $batteryPercent%${if (isCharging) " (Charging)" else ""}")
        batteryTempCelsius?.let { append(" | BatteryTemp: ${"%.1f".format(it)}°C") }
        cpuTempCelsius?.let { append(" | Thermal: ${"%.1f".format(it)}°C") }
        append(" | RAM Free: ${ramAvailableMiB}/${ramTotalMiB} MiB | ")
        append("Storage Free: ${"%.1f".format(storageFreeGb)}/${"%.1f".format(storageTotalGb)} GB | ")
        append("Network: $networkStatus | Backend: $activeBackend")
        if (userName.isNotBlank()) append(" | User: $userName")
    }
}

enum class ToolTier {
    TIER_1_STANDARD,
    TIER_2_ACCESSIBILITY
}

data class DeviceToolResult(
    val ok: Boolean,
    val summary: String,
    val tierUsed: ToolTier = ToolTier.TIER_1_STANDARD,
    val fallbackApplied: Boolean = false,
    val requiresConfirmation: Boolean = false,
    val data: Map<String, String> = emptyMap()
)

interface DeviceToolExecutor {
    suspend fun execute(toolName: String, args: JsonObject): DeviceToolResult
    fun listToolDefinitionsJson(): String
    fun getDeviceContextSnapshot(): DeviceContextSnapshot
}

/**
 * Pluggable VoiceEngine abstraction (Built-in Android offline STT/TTS by default;
 * optional downloaded Sherpa-ONNX Whisper / Piper / Kokoro packs plug in cleanly).
 */
interface VoiceEngine {
    val sttEngineId: String
    val ttsEngineId: String
    fun startListening(languageTag: String, onPartial: (String) -> Unit, onFinal: (String) -> Unit, onError: (String) -> Unit)
    fun stopListening()
    fun speak(text: String, languageTag: String = "en-IN", onDone: () -> Unit = {})
    fun stopSpeaking()
    fun shutdown()
}
