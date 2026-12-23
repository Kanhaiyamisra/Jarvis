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
    val cacheRamMiB: Int = 256,
    val cacheDiskDir: File? = null,
    val cacheDiskMaxMiB: Int = 2048,
    val cacheDiskMinTokens: Int = 1024,
    val slotSaveDir: File? = null,
    val thermalLevel: ThermalLevel = ThermalLevel.NOMINAL,
    val batteryPercent: Int = 100,
    val useJinja: Boolean = true,
    val topology: CpuTopology
)

/**
 * Observable lifecycle state of any pluggable EngineBackend.
 */
sealed interface EngineState {
    data object Idle : EngineState
    data class Starting(val modelName: String, val port: Int) : EngineState
    data class Ready(val modelName: String, val baseUrl: String, val port: Int) : EngineState
    data class Stopping(val reason: String) : EngineState
    data class Error(val message: String, val recentLogs: List<String> = emptyList()) : EngineState
}

/**
 * Pluggable local inference backend abstraction (llama.cpp in v1; future backends cleanly swappable).
 */
interface EngineBackend {
    val backendId: String
    val engineVersionTag: String
    val state: StateFlow<EngineState>
    val recentLogs: List<String>

    suspend fun start(config: ServerLaunchConfig): Result<String>
    suspend fun stop(reason: String = "User requested")
    suspend fun healthCheck(): Boolean
}
