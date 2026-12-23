package io.github.kanhaiyamisra.jarvis.devicetools

import android.content.Context
import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceContextSnapshot
import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceToolExecutor
import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceToolResult
import io.github.kanhaiyamisra.jarvis.common.contracts.ToolTier
import io.github.kanhaiyamisra.jarvis.common.runtime.ApprovalBus
import io.github.kanhaiyamisra.jarvis.common.runtime.ApprovalDecision
import io.github.kanhaiyamisra.jarvis.common.runtime.PendingApproval
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.Locale

object ToolNames {
    const val GET_DEVICE_STATUS = "get_device_status"
    const val GET_WEATHER = "get_weather"
    const val OPEN_APP = "open_app"
    const val OPEN_URL = "open_url"
    const val YOUTUBE_PLAY_OR_SEARCH = "youtube_play_or_search"
    const val MAKE_CALL = "make_call"
    const val SEND_SMS_DRAFT = "send_sms_draft"
    const val SET_ALARM = "set_alarm"
    const val SET_TIMER = "set_timer"
    const val CREATE_CALENDAR_EVENT = "create_calendar_event"
    const val TOGGLE_FLASHLIGHT = "toggle_flashlight"
    const val CONTROL_VOLUME_OR_MEDIA = "control_volume_or_media"
    const val PREPARE_MESSAGE = "prepare_message"
    const val OPEN_CONNECTIVITY_PANEL = "open_connectivity_panel"

    val ALL: List<String> = listOf(
        GET_DEVICE_STATUS,
        GET_WEATHER,
        OPEN_APP,
        OPEN_URL,
        YOUTUBE_PLAY_OR_SEARCH,
        MAKE_CALL,
        SEND_SMS_DRAFT,
        SET_ALARM,
        SET_TIMER,
        CREATE_CALENDAR_EVENT,
        TOGGLE_FLASHLIGHT,
        CONTROL_VOLUME_OR_MEDIA,
        PREPARE_MESSAGE,
        OPEN_CONNECTIVITY_PANEL
    )
}

/**
 * Full [DeviceToolExecutor] wiring all 14 Jarvis Android device tools, OpenAI-compatible
 * JSON schemas, `ApprovalBus` confirmation gates, and seamless Tier 2 -> Tier 1 fallback.
 */
class JarvisDeviceToolsExecutor(
    private val contextProviderFn: () -> DeviceContextSnapshot,
    private val actions: DeviceActions,
    private val weatherLookup: suspend (location: String, offlineOnlyMode: Boolean) -> WeatherLookupResult,
    private val offlineOnlyModeProvider: () -> Boolean = { false },
    private val tier2EnabledProvider: () -> Boolean = { false },
    private val tier2Bridge: Tier2AccessibilityBridge = JarvisAccessibilityService,
    private val approvalHandler: suspend (PendingApproval) -> ApprovalDecision = { ApprovalBus.requestApproval(it) },
    private val uiSettleDelayMs: Long = 650L
) : DeviceToolExecutor {

    /**
     * Convenience Android constructor wiring [DeviceContextProvider], [Tier1DeviceActions],
     * [OpenMeteoWeatherClient], [JarvisAccessibilityService], and [ApprovalBus].
     */
    constructor(
        context: Context,
        offlineOnlyModeProvider: () -> Boolean = { false },
        activeBackendProvider: () -> String = { "LOCAL" },
        userNameProvider: () -> String = { "" },
        tier2EnabledProvider: () -> Boolean = { false }
    ) : this(
        contextProviderFn = DeviceContextProvider(
            context = context,
            offlineOnlyModeProvider = offlineOnlyModeProvider,
            activeBackendProvider = activeBackendProvider,
            userNameProvider = userNameProvider
        )::snapshot,
        actions = Tier1DeviceActions(context),
        weatherLookup = OpenMeteoWeatherClient(
            offlineOnlyModeProvider = offlineOnlyModeProvider
        )::getWeather,
        offlineOnlyModeProvider = offlineOnlyModeProvider,
        tier2EnabledProvider = tier2EnabledProvider,
        tier2Bridge = JarvisAccessibilityService,
        approvalHandler = { ApprovalBus.requestApproval(it) }
    )

    override fun getDeviceContextSnapshot(): DeviceContextSnapshot = contextProviderFn()

    override suspend fun execute(toolName: String, args: JsonObject): DeviceToolResult {
        return when (toolName.trim()) {
            ToolNames.GET_DEVICE_STATUS -> handleGetDeviceStatus(args)
            ToolNames.GET_WEATHER -> handleGetWeather(args)
            ToolNames.OPEN_APP -> handleOpenApp(args)
            ToolNames.OPEN_URL -> handleOpenUrl(args)
            ToolNames.YOUTUBE_PLAY_OR_SEARCH -> handleYouTube(args)
            ToolNames.MAKE_CALL -> handleMakeCall(args)
            ToolNames.SEND_SMS_DRAFT -> handleSendSmsDraft(args)
            ToolNames.SET_ALARM -> handleSetAlarm(args)
            ToolNames.SET_TIMER -> handleSetTimer(args)
            ToolNames.CREATE_CALENDAR_EVENT -> handleCreateCalendarEvent(args)
            ToolNames.TOGGLE_FLASHLIGHT -> handleToggleFlashlight(args)
            ToolNames.CONTROL_VOLUME_OR_MEDIA -> handleVolumeOrMedia(args)
            ToolNames.PREPARE_MESSAGE -> handlePrepareMessage(args)
            ToolNames.OPEN_CONNECTIVITY_PANEL -> handleConnectivityPanel(args)
            else -> DeviceToolResult(ok = false, summary = "Unknown device tool: '$toolName'.")
        }
    }

    private fun handleGetDeviceStatus(args: JsonObject): DeviceToolResult {
        val snap = getDeviceContextSnapshot()
        val topic = args.stringArg("topic").orEmpty().lowercase(Locale.ROOT)
        val lead = when (topic) {
            "time" -> "Current local time is ${snap.localTime} (${snap.timeZone})."
            "date" -> "Today is ${snap.dayOfWeek}, ${snap.date}."
            "battery" -> {
                val chargingLabel = if (snap.isCharging) " (Charging)" else ""
                val tempLabel = snap.batteryTempCelsius?.let { ", ${"%.1f".format(Locale.ROOT, it)}°C" }.orEmpty()
                "Battery is ${snap.batteryPercent}%$chargingLabel$tempLabel."
            }
            "temperature", "temp" -> {
                val parts = buildList {
                    snap.batteryTempCelsius?.let { add("Battery: ${"%.1f".format(Locale.ROOT, it)}°C") }
                    snap.cpuTempCelsius?.let { add("CPU/Thermal: ${"%.1f".format(Locale.ROOT, it)}°C") }
                }
                if (parts.isNotEmpty()) parts.joinToString(" | ")
                else "Temperature sensors are unavailable on this device."
            }
            "ram", "memory" -> "RAM free: ${snap.ramAvailableMiB} / ${snap.ramTotalMiB} MiB."
            "storage" -> "Storage free: ${"%.1f".format(Locale.ROOT, snap.storageFreeGb)} / ${"%.1f".format(Locale.ROOT, snap.storageTotalGb)} GB."
            else -> snap.toCompactContextLine()
        }

        val data = buildMap {
            put("date", snap.date)
            put("localTime", snap.localTime)
            put("dayOfWeek", snap.dayOfWeek)
            put("timeZone", snap.timeZone)
            put("batteryPercent", snap.batteryPercent.toString())
            put("isCharging", snap.isCharging.toString())
            snap.batteryTempCelsius?.let { put("batteryTempCelsius", "%.1f".format(Locale.ROOT, it)) }
            snap.cpuTempCelsius?.let { put("cpuTempCelsius", "%.1f".format(Locale.ROOT, it)) }
            put("ramAvailableMiB", snap.ramAvailableMiB.toString())
            put("ramTotalMiB", snap.ramTotalMiB.toString())
            put("storageFreeGb", "%.1f".format(Locale.ROOT, snap.storageFreeGb))
            put("storageTotalGb", "%.1f".format(Locale.ROOT, snap.storageTotalGb))
            put("networkStatus", snap.networkStatus)
            put("locale", snap.locale)
            put("activeBackend", snap.activeBackend)
        }
        return DeviceToolResult(ok = true, summary = lead, tierUsed = ToolTier.TIER_1_STANDARD, data = data)
    }

    private suspend fun handleGetWeather(args: JsonObject): DeviceToolResult {
        val location = args.stringArg("location", "city", "query")
            ?: return DeviceToolResult(ok = false, summary = "Missing required argument 'location'.")
        val offlineOnly = offlineOnlyModeProvider()
        return when (val result = weatherLookup(location, offlineOnly)) {
            is WeatherLookupResult.Success -> {
                val r = result.report
                DeviceToolResult(
                    ok = true,
                    summary = r.toSummaryLine(),
                    tierUsed = ToolTier.TIER_1_STANDARD,
                    data = mapOf(
                        "location" to r.locationName,
                        "country" to (r.country ?: ""),
                        "temperatureCelsius" to "%.1f".format(Locale.ROOT, r.temperatureCelsius),
                        "humidityPercent" to r.relativeHumidityPercent.toString(),
                        "condition" to r.condition,
                        "windSpeedKmh" to "%.1f".format(Locale.ROOT, r.windSpeedKmh)
                    )
                )
            }
            is WeatherLookupResult.BlockedOffline -> DeviceToolResult(
                ok = false,
                summary = result.reason,
                data = mapOf("blockedOffline" to "true")
            )
            is WeatherLookupResult.Failure -> DeviceToolResult(
                ok = false,
                summary = result.reason
            )
        }
    }

    private fun handleOpenApp(args: JsonObject): DeviceToolResult {
        val app = args.stringArg("app", "name", "package", "label")
            ?: return DeviceToolResult(ok = false, summary = "Missing required argument 'app'.")
        return actions.openApp(app)
    }

    private fun handleOpenUrl(args: JsonObject): DeviceToolResult {
        val url = args.stringArg("url")
            ?: return DeviceToolResult(ok = false, summary = "Missing required argument 'url'.")
        return actions.openUrl(url)
    }

    private suspend fun handleYouTube(args: JsonObject): DeviceToolResult {
        val query = args.stringArg("query", "q").orEmpty()
        val autoplay = args.boolArg("autoplay") ?: false
        val tier1Result = actions.youtubePlayOrSearch(query)

        if (!autoplay || !tier1Result.ok || query.isBlank()) {
            return tier1Result
        }
        if (tier1Result.data["target"] != "youtube_app") {
            return tier1Result.copy(fallbackApplied = true)
        }

        if (!isTier2Available()) {
            return tier1Result.copy(
                fallbackApplied = true,
                summary = "${tier1Result.summary} Autoplay skipped because Tier 2 Accessibility is off — tap a video to play."
            )
        }

        if (uiSettleDelayMs > 0L) delay(uiSettleDelayMs)
        val clickedTop = tier2Bridge.tapTopYouTubeResult()
        return if (clickedTop) {
            tier1Result.copy(
                summary = "Playing top YouTube result for '$query'.",
                tierUsed = ToolTier.TIER_2_ACCESSIBILITY,
                fallbackApplied = false
            )
        } else {
            tier1Result.copy(
                summary = "${tier1Result.summary} Could not auto-select the top result — tap a video to play.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                fallbackApplied = true
            )
        }
    }

    private fun handleMakeCall(args: JsonObject): DeviceToolResult {
        val target = args.stringArg("target", "phone", "number", "contact", "to")
            ?: return DeviceToolResult(ok = false, summary = "Missing required argument 'target'.")
        return actions.makeCall(target)
    }

    private suspend fun handleSendSmsDraft(args: JsonObject): DeviceToolResult {
        val to = args.stringArg("to", "phone", "recipient", "contact")
            ?: return DeviceToolResult(ok = false, summary = "Missing required argument 'to'.")
        val body = args.stringArg("body", "message", "text").orEmpty()

        val decision = approvalHandler(
            PendingApproval(
                title = "Open SMS draft?",
                detail = "To: $to\nMessage: ${body.ifBlank { "(empty)" }}",
                scopeKey = "device:sms_draft",
                primaryActionLabel = "Open draft",
                isDeviceAction = true
            )
        )
        if (decision == ApprovalDecision.DENY) {
            return DeviceToolResult(
                ok = false,
                summary = "SMS draft cancelled by user.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                requiresConfirmation = true
            )
        }
        return actions.sendSmsDraft(to, body)
    }

    private fun handleSetAlarm(args: JsonObject): DeviceToolResult {
        val hour = args.intArg("hour")
            ?: return DeviceToolResult(ok = false, summary = "Missing required integer argument 'hour' (0-23).")
        val minute = args.intArg("minute") ?: 0
        val label = args.stringArg("label", "message").orEmpty()
        return actions.setAlarm(hour, minute, label)
    }

    private fun handleSetTimer(args: JsonObject): DeviceToolResult {
        val seconds = args.intArg("seconds", "duration_seconds")
            ?: return DeviceToolResult(ok = false, summary = "Missing required integer argument 'seconds'.")
        val label = args.stringArg("label", "message").orEmpty()
        return actions.setTimer(seconds, label)
    }

    private fun handleCreateCalendarEvent(args: JsonObject): DeviceToolResult {
        val title = args.stringArg("title", "name")
            ?: return DeviceToolResult(ok = false, summary = "Missing required argument 'title'.")
        val startEpochMs = args.longArg("start_epoch_ms", "startEpochMs", "start_time_ms") ?: 0L
        val durationMinutes = args.intArg("duration_minutes", "durationMinutes") ?: 60
        val description = args.stringArg("description", "notes").orEmpty()
        return actions.createCalendarEvent(title, startEpochMs, durationMinutes, description)
    }

    private fun handleToggleFlashlight(args: JsonObject): DeviceToolResult {
        val enabled = args.boolArg("enabled", "on", "state")
            ?: return DeviceToolResult(ok = false, summary = "Missing required boolean argument 'enabled'.")
        return actions.toggleFlashlight(enabled)
    }

    private fun handleVolumeOrMedia(args: JsonObject): DeviceToolResult {
        val action = args.stringArg("action", "command")
            ?: return DeviceToolResult(ok = false, summary = "Missing required argument 'action'.")
        return actions.controlVolumeOrMedia(action)
    }

    private suspend fun handlePrepareMessage(args: JsonObject): DeviceToolResult {
        val platform = args.stringArg("platform", "app")
            ?: return DeviceToolResult(ok = false, summary = "Missing required argument 'platform'.")
        val contactOrPhone = args.stringArg("contact_or_phone", "recipient", "to", "contact", "phone").orEmpty()
        val text = args.stringArg("text", "message", "body")
            ?: return DeviceToolResult(ok = false, summary = "Missing required argument 'text'.")
        val autoSend = args.boolArg("auto_send", "autoSend") ?: false

        val tier1Result = actions.prepareMessage(platform, contactOrPhone, text)
        if (!tier1Result.ok || !autoSend) {
            return tier1Result
        }

        val normalizedPlat = platform.trim().lowercase(Locale.ROOT)
        val expectedPkg = when (normalizedPlat) {
            "whatsapp", "wa" -> Tier1DeviceActions.PKG_WHATSAPP
            "telegram", "tg" -> Tier1DeviceActions.PKG_TELEGRAM
            else -> null
        }

        if (expectedPkg == null) {
            return tier1Result.copy(
                fallbackApplied = true,
                summary = "${tier1Result.summary} Auto-send is not supported for $platform."
            )
        }

        if (!isTier2Available()) {
            return tier1Result.copy(
                tierUsed = ToolTier.TIER_1_STANDARD,
                fallbackApplied = true,
                summary = "${tier1Result.summary} Auto-send skipped because Tier 2 Accessibility is disabled; draft is ready to send manually.",
                data = tier1Result.data + ("auto_sent" to "false")
            )
        }

        val decision = approvalHandler(
            PendingApproval(
                title = "Send $normalizedPlat message?",
                detail = buildString {
                    if (contactOrPhone.isNotBlank()) appendLine("To: $contactOrPhone")
                    append("Message: $text")
                },
                scopeKey = "device:auto_send:$normalizedPlat",
                primaryActionLabel = "Send now",
                isDeviceAction = true
            )
        )

        if (decision == ApprovalDecision.DENY) {
            return DeviceToolResult(
                ok = true,
                summary = "${tier1Result.summary} Auto-send denied; message remains as an unsent draft.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                fallbackApplied = true,
                requiresConfirmation = true,
                data = tier1Result.data + ("auto_sent" to "false")
            )
        }

        if (uiSettleDelayMs > 0L) delay(uiSettleDelayMs)
        val sent = tier2Bridge.tapSendInMessagingApp(expectedPackage = expectedPkg, userApproved = true)
        return if (sent) {
            DeviceToolResult(
                ok = true,
                summary = "Message sent on $normalizedPlat.",
                tierUsed = ToolTier.TIER_2_ACCESSIBILITY,
                fallbackApplied = false,
                data = tier1Result.data + ("auto_sent" to "true")
            )
        } else {
            DeviceToolResult(
                ok = true,
                summary = "${tier1Result.summary} Could not locate Send button; please tap Send manually.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                fallbackApplied = true,
                data = tier1Result.data + ("auto_sent" to "false")
            )
        }
    }

    private suspend fun handleConnectivityPanel(args: JsonObject): DeviceToolResult {
        val target = args.stringArg("target", "panel", "setting")
            ?: return DeviceToolResult(ok = false, summary = "Missing required argument 'target'.")
        val attemptToggle = args.boolArg("attempt_toggle", "toggle") ?: false

        if (attemptToggle && target.lowercase(Locale.ROOT) in setOf("wifi", "wi-fi", "bluetooth", "location", "gps")) {
            if (isTier2Available()) {
                val toggled = tier2Bridge.toggleQuickSettingsTile(target)
                if (toggled) {
                    return DeviceToolResult(
                        ok = true,
                        summary = "Toggled $target via Quick Settings (Experimental).",
                        tierUsed = ToolTier.TIER_2_ACCESSIBILITY,
                        fallbackApplied = false,
                        data = mapOf("target" to target, "experimental" to "true")
                    )
                }
            }
            val fallback = actions.openConnectivityPanel(target)
            return fallback.copy(
                fallbackApplied = true,
                summary = "${fallback.summary} (Quick Settings auto-toggle unavailable; opened panel instead.)"
            )
        }

        return actions.openConnectivityPanel(target)
    }

    private fun isTier2Available(): Boolean = tier2EnabledProvider() && tier2Bridge.isConnected.value

    override fun listToolDefinitionsJson(): String = TOOL_DEFINITIONS_JSON.toString()

    companion object {
        private val TOOL_DEFINITIONS_JSON: JsonArray = buildJsonArray {
            add(toolDef(
                name = ToolNames.GET_DEVICE_STATUS,
                description = "Read 100% offline local Android device telemetry: exact date, local time, timezone, battery level/charging/temp, CPU thermal temp, RAM, storage, and network status.",
                properties = {
                    putJsonObject("topic") {
                        put("type", "string")
                        put("description", "Optional focus topic: all, time, date, battery, temperature, ram, storage.")
                    }
                }
            ))
            add(toolDef(
                name = ToolNames.GET_WEATHER,
                description = "Fetch current weather using free Open-Meteo API (strictly blocked when Offline-Only/Airgap mode is enabled).",
                properties = {
                    putJsonObject("location") {
                        put("type", "string")
                        put("description", "City name (e.g., 'Mumbai', 'Delhi') or 'lat,lon' coordinates.")
                    }
                },
                required = listOf("location")
            ))
            add(toolDef(
                name = ToolNames.OPEN_APP,
                description = "Open an installed Android app by label or package name (fuzzy matched).",
                properties = {
                    putJsonObject("app") {
                        put("type", "string")
                        put("description", "App name or package (e.g., 'chrome', 'whatsapp', 'camera', 'settings').")
                    }
                },
                required = listOf("app")
            ))
            add(toolDef(
                name = ToolNames.OPEN_URL,
                description = "Open a validated http or https URL in the device browser.",
                properties = {
                    putJsonObject("url") {
                        put("type", "string")
                        put("description", "Full http:// or https:// URL.")
                    }
                },
                required = listOf("url")
            ))
            add(toolDef(
                name = ToolNames.YOUTUBE_PLAY_OR_SEARCH,
                description = "Search YouTube for a video or song. If autoplay=true and Tier 2 Accessibility is enabled, taps the top result.",
                properties = {
                    putJsonObject("query") {
                        put("type", "string")
                        put("description", "Search query for YouTube.")
                    }
                    putJsonObject("autoplay") {
                        put("type", "boolean")
                        put("description", "Attempt to tap the first video result via optional Tier 2 Accessibility.")
                    }
                },
                required = listOf("query")
            ))
            add(toolDef(
                name = ToolNames.MAKE_CALL,
                description = "Call a phone number or contact name. Uses ACTION_CALL if CALL_PHONE is granted, otherwise opens dialer safely.",
                properties = {
                    putJsonObject("target") {
                        put("type", "string")
                        put("description", "Phone number or contact display name.")
                    }
                },
                required = listOf("target")
            ))
            add(toolDef(
                name = ToolNames.SEND_SMS_DRAFT,
                description = "Open a pre-filled SMS draft after explicit user confirmation via ApprovalBus.",
                properties = {
                    putJsonObject("to") {
                        put("type", "string")
                        put("description", "Recipient phone number or contact name.")
                    }
                    putJsonObject("body") {
                        put("type", "string")
                        put("description", "SMS message body.")
                    }
                },
                required = listOf("to", "body")
            ))
            add(toolDef(
                name = ToolNames.SET_ALARM,
                description = "Set an alarm in the Android Clock app using 24-hour time.",
                properties = {
                    putJsonObject("hour") {
                        put("type", "integer")
                        put("description", "Hour in 24-hour format (0-23).")
                    }
                    putJsonObject("minute") {
                        put("type", "integer")
                        put("description", "Minute (0-59).")
                    }
                    putJsonObject("label") {
                        put("type", "string")
                        put("description", "Optional alarm label.")
                    }
                },
                required = listOf("hour")
            ))
            add(toolDef(
                name = ToolNames.SET_TIMER,
                description = "Start a countdown timer in the Android Clock app.",
                properties = {
                    putJsonObject("seconds") {
                        put("type", "integer")
                        put("description", "Duration in seconds (> 0).")
                    }
                    putJsonObject("label") {
                        put("type", "string")
                        put("description", "Optional timer label.")
                    }
                },
                required = listOf("seconds")
            ))
            add(toolDef(
                name = ToolNames.CREATE_CALENDAR_EVENT,
                description = "Open a pre-filled calendar event insert screen for user review.",
                properties = {
                    putJsonObject("title") {
                        put("type", "string")
                        put("description", "Event title.")
                    }
                    putJsonObject("start_epoch_ms") {
                        put("type", "integer")
                        put("description", "Optional start timestamp in epoch milliseconds.")
                    }
                    putJsonObject("duration_minutes") {
                        put("type", "integer")
                        put("description", "Event duration in minutes (default 60).")
                    }
                    putJsonObject("description") {
                        put("type", "string")
                        put("description", "Optional event notes.")
                    }
                },
                required = listOf("title")
            ))
            add(toolDef(
                name = ToolNames.TOGGLE_FLASHLIGHT,
                description = "Turn the device camera torch/flashlight ON or OFF.",
                properties = {
                    putJsonObject("enabled") {
                        put("type", "boolean")
                        put("description", "true to turn on, false to turn off.")
                    }
                },
                required = listOf("enabled")
            ))
            add(toolDef(
                name = ToolNames.CONTROL_VOLUME_OR_MEDIA,
                description = "Adjust media volume or dispatch media playback keys.",
                properties = {
                    putJsonObject("action") {
                        put("type", "string")
                        put("description", "One of: volume_up, volume_down, mute, unmute, play, pause, play_pause, next, previous, stop.")
                    }
                },
                required = listOf("action")
            ))
            add(toolDef(
                name = ToolNames.PREPARE_MESSAGE,
                description = "Prepare a message draft in WhatsApp, Telegram, or Instagram. Auto-send requires Tier 2 Accessibility AND explicit ApprovalBus confirmation.",
                properties = {
                    putJsonObject("platform") {
                        put("type", "string")
                        put("description", "Messaging platform: whatsapp, telegram, or instagram.")
                    }
                    putJsonObject("contact_or_phone") {
                        put("type", "string")
                        put("description", "Recipient phone number, username, or contact name.")
                    }
                    putJsonObject("text") {
                        put("type", "string")
                        put("description", "Message text to draft.")
                    }
                    putJsonObject("auto_send") {
                        put("type", "boolean")
                        put("description", "Optional Tier 2 auto-send request for WhatsApp/Telegram (always gated by ApprovalBus).")
                    }
                },
                required = listOf("platform", "text")
            ))
            add(toolDef(
                name = ToolNames.OPEN_CONNECTIVITY_PANEL,
                description = "Open Android connectivity panel/settings (Wi-Fi, Internet, Bluetooth, Location, NFC, Volume, Airplane). Experimental tile toggle falls back cleanly to panel.",
                properties = {
                    putJsonObject("target") {
                        put("type", "string")
                        put("description", "Target setting: wifi, internet, bluetooth, location, nfc, volume, airplane.")
                    }
                    putJsonObject("attempt_toggle") {
                        put("type", "boolean")
                        put("description", "Experimental: attempt Quick Settings tile toggle if Tier 2 Accessibility is enabled.")
                    }
                },
                required = listOf("target")
            ))
        }

        private fun toolDef(
            name: String,
            description: String,
            properties: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
            required: List<String> = emptyList()
        ): JsonObject = buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", name)
                put("description", description)
                putJsonObject("parameters") {
                    put("type", "object")
                    putJsonObject("properties", properties)
                    if (required.isNotEmpty()) {
                        put("required", JsonArray(required.map { JsonPrimitive(it) }))
                    }
                }
            }
        }
    }
}

private fun JsonObject.stringArg(vararg keys: String): String? {
    for (k in keys) {
        val elem = this[k] as? JsonPrimitive ?: continue
        if (elem is kotlinx.serialization.json.JsonNull) continue
        val content = elem.content.trim()
        if (content.isNotEmpty()) return content
    }
    return null
}

private fun JsonObject.intArg(vararg keys: String): Int? {
    for (k in keys) {
        val elem = this[k] as? JsonPrimitive ?: continue
        elem.intOrNull?.let { return it }
        elem.content.trim().toIntOrNull()?.let { return it }
    }
    return null
}

private fun JsonObject.longArg(vararg keys: String): Long? {
    for (k in keys) {
        val elem = this[k] as? JsonPrimitive ?: continue
        elem.longOrNull?.let { return it }
        elem.content.trim().toLongOrNull()?.let { return it }
    }
    return null
}

private fun JsonObject.boolArg(vararg keys: String): Boolean? {
    for (k in keys) {
        val elem = this[k] as? JsonPrimitive ?: continue
        elem.booleanOrNull?.let { return it }
        when (elem.content.trim().lowercase(Locale.ROOT)) {
            "true", "1", "yes", "on" -> return true
            "false", "0", "no", "off" -> return false
        }
    }
    return null
}
