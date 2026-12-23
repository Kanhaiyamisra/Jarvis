package io.github.kanhaiyamisra.jarvis.devicetools

import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceContextSnapshot
import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceToolResult
import io.github.kanhaiyamisra.jarvis.common.contracts.ToolTier
import io.github.kanhaiyamisra.jarvis.common.runtime.ApprovalDecision
import io.github.kanhaiyamisra.jarvis.common.runtime.PendingApproval
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class DeviceToolsTest {

    private val sampleSnapshot = DeviceContextSnapshot(
        date = "2026-12-23",
        localTime = "16:15:30",
        dayOfWeek = "Wednesday",
        timeZone = "Asia/Kolkata",
        batteryPercent = 82,
        isCharging = true,
        batteryTempCelsius = 33.4f,
        cpuTempCelsius = 44.2f,
        ramAvailableMiB = 3400L,
        ramTotalMiB = 7680L,
        storageFreeGb = 48.5,
        storageTotalGb = 110.2,
        networkStatus = "Wi-Fi",
        locale = "en-IN",
        activeBackend = "LOCAL",
        userName = "Kanhaiya"
    )

    // --- 1. DeterministicFastPath tests ---

    @Test
    fun fastPath_flashlightCommands() {
        val on1 = DeterministicFastPath.match("turn on flashlight")
        assertNotNull(on1)
        assertEquals(ToolNames.TOGGLE_FLASHLIGHT, on1!!.toolName)
        assertTrue(on1.args["enabled"]!!.jsonPrimitive.boolean)

        val on2 = DeterministicFastPath.match("Hey Jarvis, torch on!")
        assertNotNull(on2)
        assertEquals(ToolNames.TOGGLE_FLASHLIGHT, on2!!.toolName)
        assertTrue(on2.args["enabled"]!!.jsonPrimitive.boolean)

        val off1 = DeterministicFastPath.match("turn off flashlight")
        assertNotNull(off1)
        assertEquals(ToolNames.TOGGLE_FLASHLIGHT, off1!!.toolName)
        assertFalse(off1.args["enabled"]!!.jsonPrimitive.boolean)

        val off2 = DeterministicFastPath.match("torch off")
        assertNotNull(off2)
        assertEquals(ToolNames.TOGGLE_FLASHLIGHT, off2!!.toolName)
        assertFalse(off2.args["enabled"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun fastPath_offlineDeviceStatusCommands() {
        val cases = listOf(
            "what time is it" to "time",
            "today's date" to "date",
            "battery status" to "battery",
            "device temperature" to "temperature",
            "ram status" to "ram",
            "storage status" to "storage"
        )
        for ((prompt, expectedTopic) in cases) {
            val match = DeterministicFastPath.match(prompt)
            assertNotNull("Expected match for '$prompt'", match)
            assertEquals(ToolNames.GET_DEVICE_STATUS, match!!.toolName)
            assertEquals(expectedTopic, match.args["topic"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun fastPath_alarmsAndTimers() {
        val alarm1 = DeterministicFastPath.match("set alarm for 6:30 am")
        assertNotNull(alarm1)
        assertEquals(ToolNames.SET_ALARM, alarm1!!.toolName)
        assertEquals(6, alarm1.args["hour"]!!.jsonPrimitive.int)
        assertEquals(30, alarm1.args["minute"]!!.jsonPrimitive.int)

        val alarm2 = DeterministicFastPath.match("alarm 7 pm")
        assertNotNull(alarm2)
        assertEquals(ToolNames.SET_ALARM, alarm2!!.toolName)
        assertEquals(19, alarm2.args["hour"]!!.jsonPrimitive.int)
        assertEquals(0, alarm2.args["minute"]!!.jsonPrimitive.int)

        val alarmMidnight = DeterministicFastPath.match("set alarm for 12:15 am")
        assertEquals(0, alarmMidnight!!.args["hour"]!!.jsonPrimitive.int)
        assertEquals(15, alarmMidnight.args["minute"]!!.jsonPrimitive.int)

        val alarmNoon = DeterministicFastPath.match("set alarm for 12:30 pm")
        assertEquals(12, alarmNoon!!.args["hour"]!!.jsonPrimitive.int)
        assertEquals(30, alarmNoon.args["minute"]!!.jsonPrimitive.int)

        val alarm24h = DeterministicFastPath.match("set alarm for 22:05 for study")
        assertEquals(22, alarm24h!!.args["hour"]!!.jsonPrimitive.int)
        assertEquals(5, alarm24h.args["minute"]!!.jsonPrimitive.int)
        assertEquals("study", alarm24h.args["label"]!!.jsonPrimitive.content)

        assertNull(DeterministicFastPath.match("set alarm for 25:99"))

        val timer1 = DeterministicFastPath.match("set timer for 5 minutes")
        assertNotNull(timer1)
        assertEquals(ToolNames.SET_TIMER, timer1!!.toolName)
        assertEquals(300, timer1.args["seconds"]!!.jsonPrimitive.int)

        val timer2 = DeterministicFastPath.match("timer 30 seconds")
        assertNotNull(timer2)
        assertEquals(ToolNames.SET_TIMER, timer2!!.toolName)
        assertEquals(30, timer2.args["seconds"]!!.jsonPrimitive.int)

        val timer3 = DeterministicFastPath.match("set timer for 1 hour 30 minutes")
        assertNotNull(timer3)
        assertEquals(5400, timer3!!.args["seconds"]!!.jsonPrimitive.int)
    }

    @Test
    fun fastPath_youtubeAppsMediaAndPanels() {
        val openYt = DeterministicFastPath.match("open youtube")
        assertEquals(ToolNames.OPEN_APP, openYt!!.toolName)
        assertEquals("youtube", openYt.args["app"]!!.jsonPrimitive.content)

        val playYt = DeterministicFastPath.match("play lofi hip hop on youtube")
        assertEquals(ToolNames.YOUTUBE_PLAY_OR_SEARCH, playYt!!.toolName)
        assertEquals("lofi hip hop", playYt.args["query"]!!.jsonPrimitive.content)
        assertTrue(playYt.args["autoplay"]!!.jsonPrimitive.boolean)

        val searchYt = DeterministicFastPath.match("search kotlin coroutines on youtube")
        assertEquals(ToolNames.YOUTUBE_PLAY_OR_SEARCH, searchYt!!.toolName)
        assertEquals("kotlin coroutines", searchYt.args["query"]!!.jsonPrimitive.content)
        assertFalse(searchYt.args["autoplay"]!!.jsonPrimitive.boolean)

        for (app in listOf("chrome", "whatsapp", "camera", "settings")) {
            val m = DeterministicFastPath.match("open $app")
            assertNotNull("Expected open_app for '$app'", m)
            assertEquals(ToolNames.OPEN_APP, m!!.toolName)
            assertEquals(app, m.args["app"]!!.jsonPrimitive.content)
        }

        assertEquals("volume_up", DeterministicFastPath.match("volume up")!!.args["action"]!!.jsonPrimitive.content)
        assertEquals("volume_down", DeterministicFastPath.match("volume down")!!.args["action"]!!.jsonPrimitive.content)
        assertEquals("mute", DeterministicFastPath.match("mute")!!.args["action"]!!.jsonPrimitive.content)
        assertEquals("pause", DeterministicFastPath.match("pause music")!!.args["action"]!!.jsonPrimitive.content)
        assertEquals("next", DeterministicFastPath.match("next song")!!.args["action"]!!.jsonPrimitive.content)

        assertEquals("wifi", DeterministicFastPath.match("wifi settings")!!.args["target"]!!.jsonPrimitive.content)
        assertEquals("bluetooth", DeterministicFastPath.match("bluetooth settings")!!.args["target"]!!.jsonPrimitive.content)
        assertEquals("location", DeterministicFastPath.match("location settings")!!.args["target"]!!.jsonPrimitive.content)
        assertEquals(ToolNames.OPEN_CONNECTIVITY_PANEL, DeterministicFastPath.match("open wifi settings")!!.toolName)
    }

    @Test
    fun fastPath_returnsNullForNonMatchingOrCompoundPrompts() {
        val nonMatches = listOf(
            "",
            "   ",
            "Explain quantum computing in simple terms",
            "Write a Python function to reverse a linked list",
            "What is the temperature in New Delhi?",
            "open chrome and search for cheap flights",
            "Can you summarize my latest notes?",
            "Send a message to Rahul saying I will be late"
        )
        for (prompt in nonMatches) {
            assertNull("Expected null for '$prompt'", DeterministicFastPath.match(prompt))
        }
    }

    // --- 2. Context snapshot & thermal parsing tests ---

    @Test
    fun deviceContextSnapshot_compactLineIncludesOfflineTelemetry() {
        val line = sampleSnapshot.toCompactContextLine()
        assertTrue(line.contains("[Local Device Context — Offline OS Telemetry]"))
        assertTrue(line.contains("Wednesday, 2026-12-23"))
        assertTrue(line.contains("16:15:30 (Asia/Kolkata)"))
        assertTrue(line.contains("Battery: 82% (Charging)"))
        assertTrue(line.contains("BatteryTemp: 33.4°C"))
        assertTrue(line.contains("Thermal: 44.2°C"))
        assertTrue(line.contains("RAM Free: 3400/7680 MiB"))
        assertTrue(line.contains("Storage Free: 48.5/110.2 GB"))
        assertTrue(line.contains("Network: Wi-Fi"))
        assertTrue(line.contains("Backend: LOCAL"))
        assertTrue(line.contains("User: Kanhaiya"))

        val minimal = sampleSnapshot.copy(
            isCharging = false,
            batteryTempCelsius = null,
            cpuTempCelsius = null,
            userName = ""
        ).toCompactContextLine()
        assertFalse(minimal.contains("(Charging)"))
        assertFalse(minimal.contains("BatteryTemp"))
        assertFalse(minimal.contains("Thermal"))
        assertFalse(minimal.contains("User:"))
    }

    @Test
    fun thermalParser_handlesMillidegreesAndInvalidValues() {
        assertEquals(42.5f, DeviceContextProvider.parseThermalReadingCelsius("42500")!!, 0.01f)
        assertEquals(38.2f, DeviceContextProvider.parseThermalReadingCelsius("38.2\n")!!, 0.01f)
        assertEquals(41.5f, DeviceContextProvider.parseThermalReadingCelsius("415")!!, 0.01f)
        assertNull(DeviceContextProvider.parseThermalReadingCelsius("0"))
        assertNull(DeviceContextProvider.parseThermalReadingCelsius("not-a-temp"))
        assertNull(DeviceContextProvider.parseThermalReadingCelsius("999999"))
    }

    // --- 3. Open-Meteo strict airgap enforcement test ---

    @Test
    fun weatherClient_refusesNetworkCallsInOfflineOnlyMode() = runTest {
        val networkAttempts = AtomicInteger(0)
        val countingClient = OkHttpClient.Builder()
            .addInterceptor {
                networkAttempts.incrementAndGet()
                throw IOException("Network call should never occur in offlineOnlyMode!")
            }
            .build()

        val client = OpenMeteoWeatherClient(
            httpClient = countingClient,
            offlineOnlyModeProvider = { true }
        )

        val result = client.getWeather("Mumbai")
        assertTrue(result is WeatherLookupResult.BlockedOffline)
        assertEquals(0, networkAttempts.get())
    }

    // --- 4. Tier 2 -> Tier 1 fallback & ApprovalBus gate tests ---

    @Test
    fun executor_prepareMessageAutoSend_fallsBackWhenTier2Off() = runTest {
        val fakeActions = FakeDeviceActions()
        val fakeTier2 = FakeTier2Bridge(connected = false)
        var approvalAsked = false

        val executor = JarvisDeviceToolsExecutor(
            contextProviderFn = { sampleSnapshot },
            actions = fakeActions,
            weatherLookup = { _, _ -> WeatherLookupResult.BlockedOffline("airgap") },
            tier2EnabledProvider = { false },
            tier2Bridge = fakeTier2,
            approvalHandler = {
                approvalAsked = true
                ApprovalDecision.ALLOW_ONCE
            },
            uiSettleDelayMs = 0L
        )

        val result = executor.execute(
            ToolNames.PREPARE_MESSAGE,
            buildJsonObject {
                put("platform", "whatsapp")
                put("contact_or_phone", "+919876543210")
                put("text", "Hello!")
                put("auto_send", true)
            }
        )

        assertTrue(result.ok)
        assertEquals(ToolTier.TIER_1_STANDARD, result.tierUsed)
        assertTrue(result.fallbackApplied)
        assertFalse(approvalAsked)
        assertEquals(0, fakeTier2.tapSendCalls)
        assertEquals(1, fakeActions.prepareMessageCalls)
    }

    @Test
    fun executor_prepareMessageAutoSend_respectsApprovalDenyAndSelectorFailure() = runTest {
        val fakeActions = FakeDeviceActions()
        val fakeTier2 = FakeTier2Bridge(connected = true, sendResult = false)
        val pendingSeen = mutableListOf<PendingApproval>()

        // Case A: User denies -> tapSend must NEVER be invoked
        val denyExecutor = JarvisDeviceToolsExecutor(
            contextProviderFn = { sampleSnapshot },
            actions = fakeActions,
            weatherLookup = { _, _ -> WeatherLookupResult.BlockedOffline("airgap") },
            tier2EnabledProvider = { true },
            tier2Bridge = fakeTier2,
            approvalHandler = {
                pendingSeen += it
                ApprovalDecision.DENY
            },
            uiSettleDelayMs = 0L
        )

        val denyResult = denyExecutor.execute(
            ToolNames.PREPARE_MESSAGE,
            buildJsonObject {
                put("platform", "whatsapp")
                put("contact_or_phone", "+919876543210")
                put("text", "Hello!")
                put("auto_send", true)
            }
        )
        assertTrue(denyResult.ok)
        assertEquals(1, pendingSeen.size)
        assertTrue(pendingSeen[0].isDeviceAction)
        assertTrue(denyResult.requiresConfirmation)
        assertTrue(denyResult.fallbackApplied)
        assertEquals(ToolTier.TIER_1_STANDARD, denyResult.tierUsed)
        assertEquals(0, fakeTier2.tapSendCalls)

        // Case B: User allows, but selector fails -> clean fallback to Tier 1
        val fallbackExecutor = JarvisDeviceToolsExecutor(
            contextProviderFn = { sampleSnapshot },
            actions = fakeActions,
            weatherLookup = { _, _ -> WeatherLookupResult.BlockedOffline("airgap") },
            tier2EnabledProvider = { true },
            tier2Bridge = fakeTier2,
            approvalHandler = { ApprovalDecision.ALLOW_ONCE },
            uiSettleDelayMs = 0L
        )
        val fallbackResult = fallbackExecutor.execute(
            ToolNames.PREPARE_MESSAGE,
            buildJsonObject {
                put("platform", "whatsapp")
                put("contact_or_phone", "+919876543210")
                put("text", "Hello again!")
                put("auto_send", true)
            }
        )
        assertTrue(fallbackResult.ok)
        assertEquals(1, fakeTier2.tapSendCalls)
        assertTrue(fakeTier2.lastUserApproved)
        assertEquals(ToolTier.TIER_1_STANDARD, fallbackResult.tierUsed)
        assertTrue(fallbackResult.fallbackApplied)

        // Case C: User allows and selector succeeds -> Tier 2 success
        fakeTier2.sendResult = true
        val okResult = fallbackExecutor.execute(
            ToolNames.PREPARE_MESSAGE,
            buildJsonObject {
                put("platform", "telegram")
                put("contact_or_phone", "@kanhaiya")
                put("text", "Ping!")
                put("auto_send", true)
            }
        )
        assertTrue(okResult.ok)
        assertEquals(ToolTier.TIER_2_ACCESSIBILITY, okResult.tierUsed)
        assertFalse(okResult.fallbackApplied)
    }

    @Test
    fun executor_smsDraftDenied_doesNotLaunchSmsIntent() = runTest {
        val fakeActions = FakeDeviceActions()
        val executor = JarvisDeviceToolsExecutor(
            contextProviderFn = { sampleSnapshot },
            actions = fakeActions,
            weatherLookup = { _, _ -> WeatherLookupResult.BlockedOffline("airgap") },
            approvalHandler = { ApprovalDecision.DENY },
            uiSettleDelayMs = 0L
        )

        val result = executor.execute(
            ToolNames.SEND_SMS_DRAFT,
            buildJsonObject {
                put("to", "+919876543210")
                put("body", "Test SMS")
            }
        )
        assertFalse(result.ok)
        assertTrue(result.requiresConfirmation)
        assertEquals(0, fakeActions.smsDraftCalls)
    }

    @Test
    fun executor_youtubeAndConnectivityPanel_fallBackCleanly() = runTest {
        val fakeActions = FakeDeviceActions()
        val fakeTier2 = FakeTier2Bridge(connected = true, youtubeResult = false, qsResult = false)
        val executor = JarvisDeviceToolsExecutor(
            contextProviderFn = { sampleSnapshot },
            actions = fakeActions,
            weatherLookup = { _, _ -> WeatherLookupResult.BlockedOffline("airgap") },
            tier2EnabledProvider = { true },
            tier2Bridge = fakeTier2,
            uiSettleDelayMs = 0L
        )

        val ytRes = executor.execute(
            ToolNames.YOUTUBE_PLAY_OR_SEARCH,
            buildJsonObject {
                put("query", "ambient music")
                put("autoplay", true)
            }
        )
        assertTrue(ytRes.ok)
        assertEquals(ToolTier.TIER_1_STANDARD, ytRes.tierUsed)
        assertTrue(ytRes.fallbackApplied)

        val panelRes = executor.execute(
            ToolNames.OPEN_CONNECTIVITY_PANEL,
            buildJsonObject {
                put("target", "wifi")
                put("attempt_toggle", true)
            }
        )
        assertTrue(panelRes.ok)
        assertEquals(ToolTier.TIER_1_STANDARD, panelRes.tierUsed)
        assertTrue(panelRes.fallbackApplied)
        assertEquals(1, fakeActions.connectivityPanelCalls)
    }

    // --- 5. DeviceToolsLoopbackServer tests ---

    @Test
    fun loopbackServer_enforcesBearerAuthAndServesAllEndpoints() {
        val fakeActions = FakeDeviceActions()
        val executor = JarvisDeviceToolsExecutor(
            contextProviderFn = { sampleSnapshot },
            actions = fakeActions,
            weatherLookup = { _, _ -> WeatherLookupResult.BlockedOffline("airgap") },
            uiSettleDelayMs = 0L
        )

        val server = DeviceToolsLoopbackServer(executor)
        val port = server.start()
        try {
            assertTrue(port > 0)
            assertEquals(64, server.bearerToken.length)
            val http = OkHttpClient()
            val baseUrl = server.baseUrl
            val json = Json { ignoreUnknownKeys = true }

            // 1. Missing token -> 401
            http.newCall(Request.Builder().url("$baseUrl/health").get().build()).execute().use {
                assertEquals(401, it.code)
            }
            // 2. Wrong token -> 401
            http.newCall(
                Request.Builder()
                    .url("$baseUrl/context")
                    .header("Authorization", "Bearer ${"0".repeat(64)}")
                    .get()
                    .build()
            ).execute().use {
                assertEquals(401, it.code)
            }

            // 3. Valid token on /health -> 200
            http.newCall(
                Request.Builder()
                    .url("$baseUrl/health")
                    .header("Authorization", "Bearer ${server.bearerToken}")
                    .get()
                    .build()
            ).execute().use {
                assertEquals(200, it.code)
                val obj = json.parseToJsonElement(it.body!!.string()).jsonObject
                assertTrue(obj["ok"]!!.jsonPrimitive.boolean)
            }

            // 4. Valid token on /tools -> 200 with all 14 tool definitions
            http.newCall(
                Request.Builder()
                    .url("$baseUrl/tools")
                    .header("Authorization", "Bearer ${server.bearerToken}")
                    .get()
                    .build()
            ).execute().use {
                assertEquals(200, it.code)
                val arr = json.parseToJsonElement(it.body!!.string()).jsonArray
                assertEquals(14, arr.size)
                val names = arr.map { elem ->
                    elem.jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content
                }.toSet()
                assertEquals(ToolNames.ALL.toSet(), names)
            }

            // 5. Valid token on /context -> 200 matching snapshot
            http.newCall(
                Request.Builder()
                    .url("$baseUrl/context")
                    .header("Authorization", "Bearer ${server.bearerToken}")
                    .get()
                    .build()
            ).execute().use {
                assertEquals(200, it.code)
                val obj = json.parseToJsonElement(it.body!!.string()).jsonObject
                assertEquals("2026-12-23", obj["date"]!!.jsonPrimitive.content)
                assertEquals(82, obj["batteryPercent"]!!.jsonPrimitive.int)
            }

            // 6. Valid token on POST /execute -> 200 executing tool
            val payload = """{"name":"toggle_flashlight","arguments":{"enabled":true}}"""
                .toRequestBody("application/json".toMediaType())
            http.newCall(
                Request.Builder()
                    .url("$baseUrl/execute")
                    .header("Authorization", "Bearer ${server.bearerToken}")
                    .post(payload)
                    .build()
            ).execute().use {
                assertEquals(200, it.code)
                val obj = json.parseToJsonElement(it.body!!.string()).jsonObject
                assertTrue(obj["ok"]!!.jsonPrimitive.boolean)
                assertEquals("TIER_1_STANDARD", obj["tierUsed"]!!.jsonPrimitive.content)
                assertEquals(1, fakeActions.flashlightCalls)
            }

            // 7. Missing token on POST /execute -> 401
            val payload2 = """{"name":"toggle_flashlight","arguments":{"enabled":false}}"""
                .toRequestBody("application/json".toMediaType())
            http.newCall(
                Request.Builder()
                    .url("$baseUrl/execute")
                    .post(payload2)
                    .build()
            ).execute().use {
                assertEquals(401, it.code)
                assertEquals(1, fakeActions.flashlightCalls)
            }
        } finally {
            server.stop()
            assertFalse(server.isRunning)
        }
    }

    // --- Test fakes ---

    private class FakeDeviceActions : DeviceActions {
        var prepareMessageCalls = 0
        var smsDraftCalls = 0
        var connectivityPanelCalls = 0
        var flashlightCalls = 0

        override fun openApp(labelOrPkg: String) = DeviceToolResult(ok = true, summary = "Opened $labelOrPkg.")
        override fun openUrl(url: String) = DeviceToolResult(ok = true, summary = "Opened $url.")
        override fun youtubePlayOrSearch(query: String) = DeviceToolResult(
            ok = true,
            summary = "Searched YouTube for '$query'.",
            data = mapOf("query" to query, "target" to "youtube_app", "package" to Tier1DeviceActions.PKG_YOUTUBE)
        )
        override fun makeCall(target: String) = DeviceToolResult(ok = true, summary = "Calling $target.")
        override fun sendSmsDraft(to: String, body: String): DeviceToolResult {
            smsDraftCalls++
            return DeviceToolResult(ok = true, summary = "SMS draft opened.")
        }
        override fun setAlarm(hour: Int, minute: Int, label: String) = DeviceToolResult(ok = true, summary = "Alarm set.")
        override fun setTimer(seconds: Int, label: String) = DeviceToolResult(ok = true, summary = "Timer set.")
        override fun createCalendarEvent(title: String, startEpochMs: Long, durationMinutes: Int, description: String) =
            DeviceToolResult(ok = true, summary = "Event created.")
        override fun toggleFlashlight(enabled: Boolean): DeviceToolResult {
            flashlightCalls++
            return DeviceToolResult(ok = true, summary = "Flashlight $enabled.")
        }
        override fun controlVolumeOrMedia(action: String) = DeviceToolResult(ok = true, summary = "Media $action.")
        override fun prepareMessage(platform: String, contactOrPhone: String, text: String): DeviceToolResult {
            prepareMessageCalls++
            return DeviceToolResult(
                ok = true,
                summary = "Prepared $platform draft.",
                data = mapOf("platform" to platform)
            )
        }
        override fun openConnectivityPanel(target: String): DeviceToolResult {
            connectivityPanelCalls++
            return DeviceToolResult(ok = true, summary = "Opened $target panel.")
        }
    }

    private class FakeTier2Bridge(
        connected: Boolean,
        var sendResult: Boolean = false,
        var youtubeResult: Boolean = false,
        var qsResult: Boolean = false
    ) : Tier2AccessibilityBridge {
        private val state = MutableStateFlow(connected)
        override val isConnected: StateFlow<Boolean> = state

        var tapSendCalls = 0
        var lastUserApproved = false

        override suspend fun tapSendInMessagingApp(expectedPackage: String, userApproved: Boolean): Boolean {
            tapSendCalls++
            lastUserApproved = userApproved
            if (!userApproved || !state.value) return false
            return sendResult
        }

        override suspend fun tapTopYouTubeResult(): Boolean = state.value && youtubeResult

        override suspend fun toggleQuickSettingsTile(label: String): Boolean = state.value && qsResult
    }
}
