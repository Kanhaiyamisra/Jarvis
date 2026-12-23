package io.github.kanhaiyamisra.jarvis.assistant

import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceContextSnapshot
import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceToolExecutor
import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceToolResult
import io.github.kanhaiyamisra.jarvis.common.runtime.GlobalLlmMutex
import io.github.kanhaiyamisra.jarvis.common.runtime.LlmOwner
import io.github.kanhaiyamisra.jarvis.engine.ServerLaunchConfig
import io.github.kanhaiyamisra.jarvis.hardware.CpuCoreInfo
import io.github.kanhaiyamisra.jarvis.hardware.CpuTopology
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AssistantLogicTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fakeTopology = CpuTopology(
        socModel = "SM4450",
        hardware = "qcom",
        cores = (0..7).map { i -> CpuCoreInfo(i, if (i >= 6) 2_304_000L else 1_958_400L) },
        performanceCores = listOf(6, 7),
        efficiencyCores = (0..5).toList(),
        recommendedBackend = io.github.kanhaiyamisra.jarvis.hardware.BackendMode.AUTO_CPU,
        gpuProbeEligible = false,
        gpuNote = "CPU"
    )

    private class FakeEngineDriver : AssistantEngineDriver {
        var startCount = 0
        var stopCount = 0
        var lastConfig: ServerLaunchConfig? = null
        override var isRunning: Boolean = false

        override suspend fun start(config: ServerLaunchConfig): Result<String> {
            startCount++
            lastConfig = config
            isRunning = true
            return Result.success("http://${config.host}:${config.port}")
        }

        override suspend fun stop(reason: String) {
            stopCount++
            isRunning = false
        }
    }

    private class FakeToolExecutor(
        private val response: DeviceToolResult = DeviceToolResult(ok = true, summary = "Alarm set for 6:30 AM")
    ) : DeviceToolExecutor {
        val calls = mutableListOf<Pair<String, JsonObject>>()

        override suspend fun execute(toolName: String, args: JsonObject): DeviceToolResult {
            calls += toolName to args
            return response
        }

        override fun listToolDefinitionsJson(): String = """[{"type":"function","function":{"name":"set_alarm"}}]"""

        override fun getDeviceContextSnapshot(): DeviceContextSnapshot = DeviceContextSnapshot(
            date = "2026-12-23",
            localTime = "06:15",
            dayOfWeek = "Wed",
            timeZone = "IST",
            batteryPercent = 84,
            isCharging = false,
            batteryTempCelsius = 32.5f,
            cpuTempCelsius = 36.0f,
            ramAvailableMiB = 3400L,
            ramTotalMiB = 8192L,
            storageFreeGb = 42.0,
            storageTotalGb = 128.0,
            networkStatus = "Offline",
            locale = "en-IN",
            activeBackend = "llama.cpp"
        )
    }

    @Test
    fun `default KwsPhraseConfig has Hey and Okay ON and single Jarvis OFF`() {
        val cfg = KwsPhraseConfig()
        assertTrue(cfg.heyJarvis)
        assertTrue(cfg.okayJarvis)
        assertFalse("Single-word 'Jarvis' must default OFF due to false-trigger risk", cfg.jarvis)
    }

    @Test
    fun `KwsConfigBuilder emits exact verified BPE tokens and omits single Jarvis by default`() {
        val content = KwsConfigBuilder.buildKeywordsFileContent(
            heyJarvis = true,
            okayJarvis = true,
            jarvis = false,
            sensitivity = 0.65f
        )
        val lines = content.trim().lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("▁HE Y ▁JA R V IS :"))
        assertTrue(lines[0].endsWith("@Hey_Jarvis"))
        assertTrue(lines[1].startsWith("▁OKAY ▁JA R V IS :"))
        assertTrue(lines[1].endsWith("@Okay_Jarvis"))
    }

    @Test
    fun `all verified BPE tokens exist in bundled tokens_txt`() {
        val tokensFile = File("src/main/assets/kws/tokens.txt")
        if (!tokensFile.exists()) return
        val vocab = tokensFile.readLines()
            .mapNotNull { it.substringBefore(' ').takeIf(String::isNotBlank) }
            .toSet()

        val allTokens = listOf(
            KwsConfigBuilder.BPE_HEY_JARVIS,
            KwsConfigBuilder.BPE_OKAY_JARVIS,
            KwsConfigBuilder.BPE_JARVIS
        ).flatMap { it.split(' ') }

        for (piece in allTokens) {
            assertTrue("Missing BPE token '$piece' in tokens.txt", piece in vocab)
        }
    }

    @Test
    fun `single-word Jarvis uses strictly higher threshold (+0_18f) than multi-word phrases`() {
        val t = KwsConfigBuilder.computeThresholds(0.65f)
        assertEquals(0.18f, t.singleWordThreshold - t.baseThreshold, 0.002f)

        val content = KwsConfigBuilder.buildKeywordsFileContent(
            heyJarvis = true,
            okayJarvis = false,
            jarvis = true,
            sensitivity = 0.65f
        )
        val lines = content.trim().lines()
        assertEquals(2, lines.size)
        assertTrue(lines[1].startsWith("▁JA R V IS :"))
        assertTrue(lines[1].endsWith("@Jarvis"))
        assertTrue(lines[1].contains("#${String.format(java.util.Locale.US, "%.3f", t.singleWordThreshold)}"))
    }

    @Test
    fun `sensitivity mapping is monotonic and clamped cleanly`() {
        val strict = KwsConfigBuilder.computeThresholds(0.0f)
        val balanced = KwsConfigBuilder.computeThresholds(0.55f)
        val sensitive = KwsConfigBuilder.computeThresholds(1.5f)

        assertEquals(KwsConfigBuilder.MIN_SENSITIVITY, strict.sensitivity, 0.001f)
        assertEquals(KwsConfigBuilder.MAX_SENSITIVITY, sensitive.sensitivity, 0.001f)
        assertTrue(strict.baseThreshold > balanced.baseThreshold)
        assertTrue(balanced.baseThreshold > sensitive.baseThreshold)
        assertTrue(strict.boostScore < balanced.boostScore)
        assertTrue(balanced.boostScore < sensitive.boostScore)
    }

    @Test
    fun `disabled phrases yield empty keywords content and label decoder normalizes tags`() {
        assertEquals("", KwsConfigBuilder.buildKeywordsFileContent(false, false, false, 0.5f))
        assertEquals("Hey Jarvis", KwsConfigBuilder.decodePhraseLabel("@Hey_Jarvis"))
        assertEquals("Okay Jarvis", KwsConfigBuilder.decodePhraseLabel(KwsConfigBuilder.BPE_OKAY_JARVIS))
        assertEquals("Jarvis", KwsConfigBuilder.decodePhraseLabel("Jarvis"))
    }

    @Test
    fun `controller idle state enforces 0 MB LLM residency and NONE owner`() = runTest {
        GlobalLlmMutex.releaseOwner(LlmOwner.ASSISTANT)
        val driver = FakeEngineDriver()
        val controller = OnDemandAssistantController(
            deviceToolExecutor = FakeToolExecutor(),
            fastPathHandler = null,
            installedAssistantModelProvider = { null },
            engineDriver = driver,
            topologyProvider = { fakeTopology },
            scope = this
        )

        val state = controller.state.value
        assertFalse(state.isLlmLoaded)
        assertEquals(0, state.residentLlmMb)
        assertEquals(OnDemandAssistantController.IDLE_MODEL_PILL, state.activeModelPill)
        assertEquals(0, driver.startCount)
        assertEquals(LlmOwner.NONE, GlobalLlmMutex.activeOwner.value)
    }

    @Test
    fun `fast-path executes offline in 0 MB mode even when no model is installed`() = runTest {
        val driver = FakeEngineDriver()
        val executor = FakeToolExecutor(DeviceToolResult(ok = true, summary = "Tomorrow, 6:30 AM"))
        val controller = OnDemandAssistantController(
            deviceToolExecutor = executor,
            fastPathHandler = { q ->
                if (q.contains("alarm", ignoreCase = true)) {
                    FastPathCommand(
                        toolName = "set_alarm",
                        args = buildJsonObject { put("time", JsonPrimitive("06:30")) },
                        displayTitle = "Alarm 6:30 AM"
                    )
                } else null
            },
            installedAssistantModelProvider = { null },
            engineDriver = driver,
            topologyProvider = { fakeTopology },
            scope = this
        )

        controller.submitQuery("Set alarm 6:30 AM", initiatedByVoice = false)
        advanceUntilIdle()

        assertEquals(0, driver.startCount)
        assertFalse(controller.state.value.isLlmLoaded)
        assertEquals(0, controller.state.value.residentLlmMb)
        assertEquals(1, executor.calls.size)
        assertEquals("set_alarm", executor.calls.first().first)
        assertEquals(ActionCardStatus.EXECUTED, controller.state.value.actionCards.first().status)
    }

    @Test
    fun `no fast-path and no model returns Store Fast Assistant hint with 0 MB loaded`() = runTest {
        val driver = FakeEngineDriver()
        val controller = OnDemandAssistantController(
            deviceToolExecutor = FakeToolExecutor(),
            fastPathHandler = { null },
            installedAssistantModelProvider = { null },
            engineDriver = driver,
            topologyProvider = { fakeTopology },
            scope = this
        )

        controller.submitQuery("Summarize my schedule", initiatedByVoice = false)
        advanceUntilIdle()

        assertEquals(0, driver.startCount)
        assertFalse(controller.state.value.isLlmLoaded)
        assertNotNull(controller.state.value.missingModelHint)
        assertTrue(controller.state.value.replyText.contains("Fast Assistant"))
    }

    @Test
    fun `on-demand model loads on port 18082 stages WhatsApp confirmation and unloads on dismiss`() = runTest {
        val modelFile = tempFolder.newFile("Qwen3-0.6B-Q4_K_M.gguf").apply { writeBytes(ByteArray(1024)) }
        val driver = FakeEngineDriver()
        val executor = FakeToolExecutor(DeviceToolResult(ok = true, summary = "Message sent"))
        var clock = 1000L

        val chatClient = object : AssistantChatClient {
            override suspend fun complete(
                baseUrl: String,
                systemPrompt: String,
                userQuery: String,
                toolsJson: String
            ): Result<LlmChatCompletion> {
                clock += 1150L
                return Result.success(
                    LlmChatCompletion(
                        content = "",
                        toolCalls = listOf(
                            LlmToolCall(
                                id = "c1",
                                name = "send_whatsapp_message",
                                arguments = buildJsonObject {
                                    put("recipient", JsonPrimitive("Rahul"))
                                    put("message", JsonPrimitive("On my way!"))
                                }
                            )
                        )
                    )
                )
            }
        }

        val testDispatcher = StandardTestDispatcher(testScheduler)
        val controller = OnDemandAssistantController(
            deviceToolExecutor = executor,
            fastPathHandler = { null },
            installedAssistantModelProvider = {
                AssistantModelSpec("qwen3-0.6b", "Qwen3-0.6B (Assistant)", modelFile)
            },
            engineDriver = driver,
            chatClient = chatClient,
            topologyProvider = { fakeTopology },
            scope = TestScope(testDispatcher),
            idleUnloadDelayMs = 30_000L,
            clockMs = { clock }
        )

        controller.submitQuery("Message Rahul on WhatsApp: On my way!")
        advanceTimeBy(100L)
        runCurrent()

        assertEquals(1, driver.startCount)
        assertEquals(18082, driver.lastConfig?.port)
        assertEquals(2048, driver.lastConfig?.contextSize)
        assertTrue(controller.state.value.isLlmLoaded)
        assertEquals(LlmOwner.ASSISTANT, GlobalLlmMutex.activeOwner.value)
        assertEquals(ActionCardStatus.PENDING_CONFIRMATION, controller.state.value.actionCards.first().status)
        assertEquals(0, executor.calls.size) // Not sent before confirmation!

        // Confirm pending action
        val cardId = controller.state.value.actionCards.first().id
        controller.confirmPendingAction(cardId)
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(1, executor.calls.size)
        assertEquals(ActionCardStatus.EXECUTED, controller.state.value.actionCards.first().status)

        // Dismiss immediately unloads LLM and releases mutex
        controller.dismiss()
        assertFalse(controller.state.value.isLlmLoaded)
        assertEquals(0, controller.state.value.residentLlmMb)
        assertEquals(1, driver.stopCount)
        assertEquals(LlmOwner.NONE, GlobalLlmMutex.activeOwner.value)
        assertNull(controller.state.value.errorMessage)
    }

    @Test
    fun `idle timer auto-unloads assistant model after 30 seconds`() = runTest {
        val modelFile = tempFolder.newFile("LFM2.5-350M-Q4_K_M.gguf").apply { writeBytes(ByteArray(1024)) }
        val driver = FakeEngineDriver()
        val chatClient = object : AssistantChatClient {
            override suspend fun complete(
                baseUrl: String,
                systemPrompt: String,
                userQuery: String,
                toolsJson: String
            ): Result<LlmChatCompletion> = Result.success(LlmChatCompletion("Hello!"))
        }

        val controller = OnDemandAssistantController(
            deviceToolExecutor = FakeToolExecutor(),
            fastPathHandler = { null },
            installedAssistantModelProvider = {
                AssistantModelSpec("lfm2.5-350m", "LFM2.5-350M (Assistant)", modelFile)
            },
            engineDriver = driver,
            chatClient = chatClient,
            topologyProvider = { fakeTopology },
            scope = this,
            idleUnloadDelayMs = 30_000L
        )

        controller.submitQuery("Hi Jarvis")
        testScheduler.runCurrent()
        assertTrue(controller.state.value.isLlmLoaded)

        advanceTimeBy(30_001L)
        testScheduler.runCurrent()

        assertFalse(controller.state.value.isLlmLoaded)
        assertEquals(0, controller.state.value.residentLlmMb)
        assertEquals(1, driver.stopCount)
        assertEquals(LlmOwner.NONE, GlobalLlmMutex.activeOwner.value)
    }

    @Test
    fun `VoicePackRegistry reports packs absent until real model files exist`() {
        val filesDir = tempFolder.newFolder("files")
        val registry = VoicePackRegistry(filesDir)
        assertTrue(registry.installedPackIds().isEmpty())

        val whisperDir = registry.getPackDirectory("whisper-tiny-int8").apply { mkdirs() }
        File(whisperDir, "tiny-encoder.int8.onnx").writeBytes(ByteArray(64))

        assertTrue(registry.isPackPresent("whisper-tiny-int8"))
        assertFalse(registry.isPackPresent("piper-en-lessac-medium"))
    }
}
