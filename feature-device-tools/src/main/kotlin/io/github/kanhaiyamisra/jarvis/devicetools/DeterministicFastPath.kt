package io.github.kanhaiyamisra.jarvis.devicetools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

data class FastPathMatch(
    val toolName: String,
    val args: JsonObject
)

/**
 * Pure-JVM deterministic parser for instant zero-LLM offline device commands.
 * Returns null whenever the prompt is ambiguous, compound, or requires LLM reasoning.
 */
object DeterministicFastPath {

    private val WAKE_PREFIX_REGEX = Regex(
        """^(?:(?:hey|ok|okay)\s+jarvis|jarvis)[,:\s]+""",
        RegexOption.IGNORE_CASE
    )
    private val POLITE_PREFIX_REGEX = Regex(
        """^(?:please\s+|can you\s+(?:please\s+)?|could you\s+(?:please\s+)?|would you\s+(?:please\s+)?)""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_PUNCT_REGEX = Regex("""[.!?\s]+$""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    // 1. Flashlight / Torch
    private val FLASHLIGHT_ON_REGEX = Regex(
        """^(?:(?:turn|switch)\s+on\s+(?:the\s+)?(?:flashlight|torch)|(?:enable)\s+(?:the\s+)?(?:flashlight|torch)|(?:flashlight|torch)\s+on)$"""
    )
    private val FLASHLIGHT_OFF_REGEX = Regex(
        """^(?:(?:turn|switch)\s+off\s+(?:the\s+)?(?:flashlight|torch)|(?:disable)\s+(?:the\s+)?(?:flashlight|torch)|(?:flashlight|torch)\s+off)$"""
    )

    // 2. Device status (time, date, battery, temp, RAM, storage)
    private val STATUS_TIME_REGEX = Regex(
        """^(?:what(?:'s| is)\s+(?:the\s+)?(?:current\s+)?time(?:\s+now|\s+is\s+it)?|what\s+time\s+is\s+it|tell\s+me\s+the\s+time|current\s+time|time(?:\s+now)?)$"""
    )
    private val STATUS_DATE_REGEX = Regex(
        """^(?:today(?:'s)?\s+date|what(?:'s| is)\s+(?:today(?:'s)?\s+)?(?:the\s+)?date(?:\s+today)?|what\s+date\s+is\s+it|current\s+date|what\s+day\s+is\s+it(?:\s+today)?)$"""
    )
    private val STATUS_BATTERY_REGEX = Regex(
        """^(?:battery(?:\s+(?:status|level|percent|percentage|info))?|how\s+much\s+battery(?:\s+is\s+left|\s+do\s+i\s+have)?|what(?:'s| is)\s+(?:my|the)\s+battery(?:\s+level|\s+percentage)?)$"""
    )
    private val STATUS_TEMP_REGEX = Regex(
        """^(?:(?:device|phone|battery|cpu|system)\s+temp(?:erature)?|temp(?:erature)?\s+status|how\s+hot\s+is\s+(?:my|the)\s+(?:phone|device))$"""
    )
    private val STATUS_RAM_REGEX = Regex(
        """^(?:(?:ram|memory)\s+status|(?:free|available)\s+(?:ram|memory)|how\s+much\s+(?:ram|memory)(?:\s+is\s+(?:free|available|left))?)$"""
    )
    private val STATUS_STORAGE_REGEX = Regex(
        """^(?:storage\s+status|(?:free|available)\s+storage|disk\s+space|storage\s+left|how\s+much\s+storage(?:\s+is\s+(?:free|available|left))?)$"""
    )
    private val STATUS_ALL_REGEX = Regex(
        """^(?:device|phone|system)\s+status$"""
    )

    // 3. Alarm
    private val ALARM_REGEX = Regex(
        """^(?:(?:set\s+(?:an?\s+)?alarm(?:\s+(?:for|at))?|alarm(?:\s+(?:for|at))?|wake\s+me\s+up\s+at)\s+)(\d{1,2})(?::(\d{2}))?\s*(a\.?m\.?|p\.?m\.?)?(?:\s+(?:for|labeled|called|named)\s+(.+))?$"""
    )

    // 4. Timer
    private val TIMER_PREFIX_REGEX = Regex(
        """^(?:set\s+(?:a\s+)?timer(?:\s+for)?|timer(?:\s+for)?)\s+(.+)$"""
    )
    private val DURATION_PART_REGEX = Regex(
        """(\d+)\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\b"""
    )
    private val TIMER_LABEL_REGEX = Regex("""^(?:for|labeled|called|named)\s+(.+)$""")

    // 5. YouTube
    private val YOUTUBE_PLAY_REGEX = Regex("""^play\s+(.+?)\s+on\s+youtube$""")
    private val YOUTUBE_SEARCH_REGEX = Regex("""^(?:search\s+(.+?)\s+on\s+youtube|search\s+youtube\s+for\s+(.+))$""")
    private val YOUTUBE_OPEN_REGEX = Regex("""^(?:open|launch|start)\s+youtube$""")

    // 6. Connectivity panels (evaluated BEFORE generic open <app>)
    private val WIFI_PANEL_REGEX = Regex(
        """^(?:(?:open|show)\s+)?wi-?fi\s+(?:settings|panel)$|^(?:turn|switch)\s+(?:on|off)\s+wi-?fi$"""
    )
    private val BLUETOOTH_PANEL_REGEX = Regex(
        """^(?:(?:open|show)\s+)?bluetooth\s+(?:settings|panel)$|^(?:turn|switch)\s+(?:on|off)\s+bluetooth$"""
    )
    private val LOCATION_PANEL_REGEX = Regex(
        """^(?:(?:open|show)\s+)?(?:location|gps)\s+(?:settings|panel)$|^(?:turn|switch)\s+(?:on|off)\s+(?:location|gps)$"""
    )
    private val INTERNET_PANEL_REGEX = Regex(
        """^(?:(?:open|show)\s+)?(?:internet|mobile\s+data|cellular)\s+(?:settings|panel)$"""
    )

    // 7. Volume & media controls
    private val VOLUME_UP_REGEX = Regex("""^(?:volume\s+up|turn\s+up\s+(?:the\s+)?volume|increase\s+(?:the\s+)?volume|louder)$""")
    private val VOLUME_DOWN_REGEX = Regex("""^(?:volume\s+down|turn\s+down\s+(?:the\s+)?volume|decrease\s+(?:the\s+)?volume|lower\s+(?:the\s+)?volume|quieter)$""")
    private val MUTE_REGEX = Regex("""^(?:mute(?:\s+(?:volume|audio|sound|media))?|silence(?:\s+(?:volume|audio))?)$""")
    private val UNMUTE_REGEX = Regex("""^(?:unmute(?:\s+(?:volume|audio|sound|media))?)$""")
    private val MEDIA_PAUSE_REGEX = Regex("""^(?:pause(?:\s+(?:music|song|audio|playback))?|stop\s+(?:music|song|audio|playback))$""")
    private val MEDIA_PLAY_REGEX = Regex("""^(?:(?:play|resume)\s+(?:music|song|audio|playback)|resume)$""")
    private val MEDIA_TOGGLE_REGEX = Regex("""^(?:play\s*/?\s*pause|toggle\s+playback)$""")
    private val MEDIA_NEXT_REGEX = Regex("""^(?:next\s+(?:song|track|music)|skip(?:\s+(?:song|track))?)$""")
    private val MEDIA_PREV_REGEX = Regex("""^(?:(?:previous|prev|last)\s+(?:song|track|music))$""")

    // 8. Generic open <app>
    private val OPEN_APP_REGEX = Regex("""^(?:open|launch|start)\s+(?:the\s+)?(.+?)(?:\s+app)?$""")
    private val COMPOUND_TOKENS = listOf(" and ", " then ", " with ", " because ", " while ", " after ")

    fun match(rawInput: String): FastPathMatch? {
        val normalized = normalize(rawInput)
        if (normalized.isEmpty()) return null

        // 1. Flashlight / Torch
        if (FLASHLIGHT_ON_REGEX.matches(normalized)) {
            return FastPathMatch(ToolNames.TOGGLE_FLASHLIGHT, buildJsonObject { put("enabled", true) })
        }
        if (FLASHLIGHT_OFF_REGEX.matches(normalized)) {
            return FastPathMatch(ToolNames.TOGGLE_FLASHLIGHT, buildJsonObject { put("enabled", false) })
        }

        // 2. Offline device telemetry
        when {
            STATUS_TIME_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.GET_DEVICE_STATUS, buildJsonObject { put("topic", "time") })
            STATUS_DATE_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.GET_DEVICE_STATUS, buildJsonObject { put("topic", "date") })
            STATUS_BATTERY_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.GET_DEVICE_STATUS, buildJsonObject { put("topic", "battery") })
            STATUS_TEMP_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.GET_DEVICE_STATUS, buildJsonObject { put("topic", "temperature") })
            STATUS_RAM_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.GET_DEVICE_STATUS, buildJsonObject { put("topic", "ram") })
            STATUS_STORAGE_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.GET_DEVICE_STATUS, buildJsonObject { put("topic", "storage") })
            STATUS_ALL_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.GET_DEVICE_STATUS, buildJsonObject { put("topic", "all") })
        }

        // 3. Alarm
        parseAlarm(normalized)?.let { return it }

        // 4. Timer
        parseTimer(normalized)?.let { return it }

        // 5. YouTube (checked before media play and generic open app)
        if (YOUTUBE_OPEN_REGEX.matches(normalized)) {
            return FastPathMatch(ToolNames.OPEN_APP, buildJsonObject { put("app", "youtube") })
        }
        YOUTUBE_PLAY_REGEX.matchEntire(normalized)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotEmpty()) {
                return FastPathMatch(
                    ToolNames.YOUTUBE_PLAY_OR_SEARCH,
                    buildJsonObject {
                        put("query", query)
                        put("autoplay", true)
                    }
                )
            }
        }
        YOUTUBE_SEARCH_REGEX.matchEntire(normalized)?.let { m ->
            val query = m.groupValues[1].ifBlank { m.groupValues[2] }.trim()
            if (query.isNotEmpty()) {
                return FastPathMatch(
                    ToolNames.YOUTUBE_PLAY_OR_SEARCH,
                    buildJsonObject {
                        put("query", query)
                        put("autoplay", false)
                    }
                )
            }
        }

        // 6. Connectivity panels (checked before generic open app)
        when {
            WIFI_PANEL_REGEX.matches(normalized) ->
                return FastPathMatch(
                    ToolNames.OPEN_CONNECTIVITY_PANEL,
                    buildJsonObject {
                        put("target", "wifi")
                        put("attempt_toggle", normalized.startsWith("turn ") || normalized.startsWith("switch "))
                    }
                )
            BLUETOOTH_PANEL_REGEX.matches(normalized) ->
                return FastPathMatch(
                    ToolNames.OPEN_CONNECTIVITY_PANEL,
                    buildJsonObject {
                        put("target", "bluetooth")
                        put("attempt_toggle", normalized.startsWith("turn ") || normalized.startsWith("switch "))
                    }
                )
            LOCATION_PANEL_REGEX.matches(normalized) ->
                return FastPathMatch(
                    ToolNames.OPEN_CONNECTIVITY_PANEL,
                    buildJsonObject {
                        put("target", "location")
                        put("attempt_toggle", normalized.startsWith("turn ") || normalized.startsWith("switch "))
                    }
                )
            INTERNET_PANEL_REGEX.matches(normalized) ->
                return FastPathMatch(
                    ToolNames.OPEN_CONNECTIVITY_PANEL,
                    buildJsonObject { put("target", "internet") }
                )
        }

        // 7. Volume & media controls
        when {
            VOLUME_UP_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.CONTROL_VOLUME_OR_MEDIA, buildJsonObject { put("action", "volume_up") })
            VOLUME_DOWN_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.CONTROL_VOLUME_OR_MEDIA, buildJsonObject { put("action", "volume_down") })
            MUTE_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.CONTROL_VOLUME_OR_MEDIA, buildJsonObject { put("action", "mute") })
            UNMUTE_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.CONTROL_VOLUME_OR_MEDIA, buildJsonObject { put("action", "unmute") })
            MEDIA_PAUSE_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.CONTROL_VOLUME_OR_MEDIA, buildJsonObject { put("action", "pause") })
            MEDIA_PLAY_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.CONTROL_VOLUME_OR_MEDIA, buildJsonObject { put("action", "play") })
            MEDIA_TOGGLE_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.CONTROL_VOLUME_OR_MEDIA, buildJsonObject { put("action", "play_pause") })
            MEDIA_NEXT_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.CONTROL_VOLUME_OR_MEDIA, buildJsonObject { put("action", "next") })
            MEDIA_PREV_REGEX.matches(normalized) ->
                return FastPathMatch(ToolNames.CONTROL_VOLUME_OR_MEDIA, buildJsonObject { put("action", "previous") })
        }

        // 8. Open <app>
        OPEN_APP_REGEX.matchEntire(normalized)?.let { m ->
            val appName = m.groupValues[1].trim()
            val words = appName.split(' ').filter { it.isNotEmpty() }
            val isCompound = COMPOUND_TOKENS.any { it in appName } || appName.contains(" to ") || appName.contains(" for ")
            if (words.isNotEmpty() && words.size <= 4 && !isCompound) {
                return FastPathMatch(ToolNames.OPEN_APP, buildJsonObject { put("app", appName) })
            }
        }

        return null
    }

    private fun parseAlarm(normalized: String): FastPathMatch? {
        val m = ALARM_REGEX.matchEntire(normalized) ?: return null
        val rawHour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        val meridiem = m.groupValues[3].replace(".", "")
        val label = m.groupValues[4].trim()

        if (minute !in 0..59) return null

        val hour24 = when (meridiem) {
            "am" -> {
                if (rawHour !in 1..12) return null
                if (rawHour == 12) 0 else rawHour
            }
            "pm" -> {
                if (rawHour !in 1..12) return null
                if (rawHour == 12) 12 else rawHour + 12
            }
            else -> {
                if (rawHour !in 0..23) return null
                rawHour
            }
        }

        return FastPathMatch(
            ToolNames.SET_ALARM,
            buildJsonObject {
                put("hour", hour24)
                put("minute", minute)
                if (label.isNotEmpty()) put("label", label)
            }
        )
    }

    private fun parseTimer(normalized: String): FastPathMatch? {
        val m = TIMER_PREFIX_REGEX.matchEntire(normalized) ?: return null
        val rest = m.groupValues[1].trim()
        val matches = DURATION_PART_REGEX.findAll(rest).toList()
        if (matches.isEmpty()) return null

        var totalSeconds = 0L
        var lastEnd = 0
        for (part in matches) {
            val between = rest.substring(lastEnd, part.range.first).trim()
            if (between.isNotEmpty() && between != "and") return null
            val amount = part.groupValues[1].toLongOrNull() ?: return null
            val unit = part.groupValues[2]
            val multiplier = when {
                unit.startsWith("h") -> 3600L
                unit.startsWith("m") -> 60L
                unit.startsWith("s") -> 1L
                else -> return null
            }
            totalSeconds += amount * multiplier
            lastEnd = part.range.last + 1
        }

        if (totalSeconds <= 0L || totalSeconds > 86_400L * 7L) return null

        val tail = rest.substring(lastEnd).trim()
        val label = if (tail.isEmpty()) {
            ""
        } else {
            TIMER_LABEL_REGEX.matchEntire(tail)?.groupValues?.get(1)?.trim() ?: return null
        }

        return FastPathMatch(
            ToolNames.SET_TIMER,
            buildJsonObject {
                put("seconds", totalSeconds.toInt())
                if (label.isNotEmpty()) put("label", label)
            }
        )
    }

    private fun normalize(rawInput: String): String {
        var text = rawInput.trim().lowercase(Locale.ROOT)
        text = text.replace(MULTI_SPACE_REGEX, " ")
        text = text.replace(TRAILING_PUNCT_REGEX, "")
        text = text.replace(WAKE_PREFIX_REGEX, "")
        text = text.replace(POLITE_PREFIX_REGEX, "")
        text = text.replace(TRAILING_PUNCT_REGEX, "")
        return text.trim()
    }
}
