package io.github.kanhaiyamisra.jarvis.engine

import io.github.kanhaiyamisra.jarvis.hardware.BackendMode
import io.github.kanhaiyamisra.jarvis.hardware.CpuTopology
import io.github.kanhaiyamisra.jarvis.hardware.KvCacheQuant
import io.github.kanhaiyamisra.jarvis.hardware.ThermalLevel
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Speculative decoding modes supported by pinned llama.cpp b13648.
 */
enum class SpeculativeMode(val llamaFlag: String) {
    NONE("none"),
    DRAFT_MTP("draft-mtp"),
    DRAFT_DFLASH2("draft-dflash2")
}

/**
 * Reasoning / Thinking mode flag passed to llama-server.
 */
enum class ReasoningMode(val llamaFlag: String) {
    OFF("off"),
    AUTO("auto"),
    ON("on")
}

/**
 * Live runtime inference metrics surfaced on the Active Engine Pill and chat cards.
 */
data class EngineTelemetry(
    val ttftMs: Long? = null,
    val prefillTps: Double? = null,
    val decodeTps: Double? = null,
    val ctxUsed: Int = 0,
    val ctxMax: Int = 0,
    val loadedRssMb: Long = 0L
)

/**
 * Full configuration to launch a local loopback inference server.
 */
data class ServerLaunchConfig(
    val modelFile: File,
    val host: String = "127.0.0.1",
    val port: Int = 18080,
    val contextSize: Int = 8192,
    val kvQuant: KvCacheQuant = KvCacheQuant.Q4_0,
    val mmprojFile: File? = null,
    val draftModelFile: File? = null,
    val speculativeMode: SpeculativeMode = SpeculativeMode.NONE,
    val reasoningMode: ReasoningMode = ReasoningMode.OFF,
    val backendMode: BackendMode = BackendMode.AUTO_CPU,
    val parallelSlots: Int = 1,
    val batchSize: Int = 512,
    val ubatchSize: Int = 256,
    val overrideDecodeThreads: Int = 0,
    val overrideBatchThreads: Int = 0,
    val cacheReuseTokens: Int = 256,
    val slotPromptSimilarity: Float = 0.5f,
    val priorityLevel: Int = 2,
    val cacheRamMiB: Int = 256,
    val cacheDiskDir: File? = null,
    val cacheDiskMaxMiB: Int = 2048,
    val cacheDiskMinTokens: Int = 1024,
    val slotSaveDir: File? = null,
    val thermalLevel: ThermalLevel = ThermalLevel.NOMINAL,
    val batteryPercent: Int = 100,
    val useJinja: Boolean = true,
    val startupTimeoutMs: Long = 25_000L,
    val topology: CpuTopology
)

/**
 * Observable lifecycle state of any pluggable EngineBackend.
 */
sealed interface EngineState {
    data object Idle : EngineState

    data class Starting(
        val modelName: String,
        val port: Int,
        val stage: String = "Starting engine",
        val elapsedMs: Long = 0L,
        val recentLogs: List<String> = emptyList()
    ) : EngineState

    data class Ready(
        val modelName: String,
        val baseUrl: String,
        val port: Int,
        val contextSize: Int = 0,
        val kvQuant: String = "q4_0",
        val visionActive: Boolean = false,
        val mtpActive: Boolean = false,
        val modelFilePath: String = "",
        val loadedRssMb: Long = 0L,
        val telemetry: EngineTelemetry = EngineTelemetry()
    ) : EngineState

    data class Stopping(val reason: String) : EngineState

    data class Error(
        val message: String,
        val recentLogs: List<String> = emptyList(),
        val exitCode: Int? = null,
        val signalName: String? = null,
        val contextSize: Int? = null,
        val modelName: String? = null
    ) : EngineState
}

/**
 * Pluggable local inference backend abstraction (llama.cpp + libjarvis-engine.so).
 */
interface EngineBackend {
    val backendId: String
    val engineVersionTag: String
    val state: StateFlow<EngineState>
    val recentLogs: List<String>

    suspend fun start(config: ServerLaunchConfig): Result<String>
    suspend fun stop(reason: String = "User requested")
    suspend fun healthCheck(): Boolean
    fun updateTelemetry(update: (EngineTelemetry) -> EngineTelemetry) {}
    fun refreshLoadedRssMb(): Long = 0L
}
