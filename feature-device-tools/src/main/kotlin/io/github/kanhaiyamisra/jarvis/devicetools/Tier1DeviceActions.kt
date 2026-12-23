package io.github.kanhaiyamisra.jarvis.devicetools

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceToolResult
import io.github.kanhaiyamisra.jarvis.common.contracts.ToolTier
import java.util.Locale
import kotlin.math.min

/**
 * Abstraction for Tier 1 standard Android actions (zero Accessibility required).
 * Implemented by [Tier1DeviceActions] and faked easily in JVM unit tests.
 */
interface DeviceActions {
    fun openApp(labelOrPkg: String): DeviceToolResult
    fun openUrl(url: String): DeviceToolResult
    fun youtubePlayOrSearch(query: String): DeviceToolResult
    fun makeCall(target: String): DeviceToolResult
    fun sendSmsDraft(to: String, body: String): DeviceToolResult
    fun setAlarm(hour: Int, minute: Int, label: String = ""): DeviceToolResult
    fun setTimer(seconds: Int, label: String = ""): DeviceToolResult
    fun createCalendarEvent(
        title: String,
        startEpochMs: Long,
        durationMinutes: Int = 60,
        description: String = ""
    ): DeviceToolResult
    fun toggleFlashlight(enabled: Boolean): DeviceToolResult
    fun controlVolumeOrMedia(action: String): DeviceToolResult
    fun prepareMessage(platform: String, contactOrPhone: String, text: String): DeviceToolResult
    fun openConnectivityPanel(target: String): DeviceToolResult
}

/**
 * Always-on Tier 1 Android OS actions requiring ZERO Accessibility Service permissions.
 */
class Tier1DeviceActions(context: Context) : DeviceActions {

    private val appContext: Context = context.applicationContext ?: context

    override fun openApp(labelOrPkg: String): DeviceToolResult {
        val raw = labelOrPkg.trim()
        if (raw.isEmpty()) {
            return DeviceToolResult(ok = false, summary = "App name or package cannot be empty.")
        }
        val lower = raw.lowercase(Locale.ROOT)
        val pm = appContext.packageManager

        // Built-in system/category shortcuts first
        specialShortcutIntent(lower)?.let { shortcut ->
            if (tryStartActivity(shortcut)) {
                return DeviceToolResult(
                    ok = true,
                    summary = "Opened $raw.",
                    tierUsed = ToolTier.TIER_1_STANDARD,
                    data = mapOf("app" to raw)
                )
            }
        }

        // Exact package launch
        pm.getLaunchIntentForPackage(raw)?.let { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (tryStartActivity(intent)) {
                return DeviceToolResult(
                    ok = true,
                    summary = "Opened $raw.",
                    tierUsed = ToolTier.TIER_1_STANDARD,
                    data = mapOf("package" to raw)
                )
            }
        }

        // Well-known alias packages
        KNOWN_APP_PACKAGES[lower]?.let { pkg ->
            pm.getLaunchIntentForPackage(pkg)?.let { intent ->
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (tryStartActivity(intent)) {
                    return DeviceToolResult(
                        ok = true,
                        summary = "Opened $raw.",
                        tierUsed = ToolTier.TIER_1_STANDARD,
                        data = mapOf("package" to pkg)
                    )
                }
            }
        }

        // Fuzzy match across launcher activities + installed applications
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val launchables = queryIntentActivitiesCompat(pm, launcherIntent)
        val candidates = mutableListOf<AppCandidate>()
        val seenPkgs = mutableSetOf<String>()

        for (ri in launchables) {
            val pkg = ri.activityInfo?.packageName ?: continue
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
            val score = fuzzyMatchScore(lower, label, pkg)
            if (score > 0) {
                candidates += AppCandidate(label = label, packageName = pkg, score = score)
            }
            seenPkgs += pkg
        }

        // Also check installed applications in case a package wasn't returned by launcher query
        for (ai in getInstalledApplicationsCompat(pm)) {
            if (ai.packageName in seenPkgs) continue
            if (pm.getLaunchIntentForPackage(ai.packageName) == null) continue
            val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(ai.packageName)
            val score = fuzzyMatchScore(lower, label, ai.packageName)
            if (score > 0) {
                candidates += AppCandidate(label = label, packageName = ai.packageName, score = score)
            }
        }

        val best = candidates.maxByOrNull { it.score }
            ?: return DeviceToolResult(ok = false, summary = "Could not find an installed app matching '$raw'.")

        val intent = pm.getLaunchIntentForPackage(best.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return DeviceToolResult(ok = false, summary = "App '${best.label}' has no launchable activity.")

        return if (tryStartActivity(intent)) {
            DeviceToolResult(
                ok = true,
                summary = "Opened ${best.label}.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("label" to best.label, "package" to best.packageName)
            )
        } else {
            DeviceToolResult(ok = false, summary = "Failed to launch ${best.label}.")
        }
    }

    override fun openUrl(url: String): DeviceToolResult {
        val trimmed = url.trim()
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
            ?: return DeviceToolResult(ok = false, summary = "Invalid URL: '$trimmed'.")
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https" || uri.host.isNullOrBlank()) {
            return DeviceToolResult(
                ok = false,
                summary = "Blocked URL '$trimmed': only valid http:// and https:// URLs are allowed."
            )
        }

        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (tryStartActivity(intent)) {
            DeviceToolResult(
                ok = true,
                summary = "Opened ${uri.host} in browser.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("url" to trimmed)
            )
        } else {
            DeviceToolResult(ok = false, summary = "No browser available to open '$trimmed'.")
        }
    }

    override fun youtubePlayOrSearch(query: String): DeviceToolResult {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            val launch = appContext.packageManager.getLaunchIntentForPackage(PKG_YOUTUBE)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launch != null && tryStartActivity(launch)) {
                return DeviceToolResult(
                    ok = true,
                    summary = "Opened YouTube.",
                    tierUsed = ToolTier.TIER_1_STANDARD,
                    data = mapOf("target" to "youtube_app", "package" to PKG_YOUTUBE)
                )
            }
            return openUrl("https://www.youtube.com")
        }

        // 1. Primary: ACTION_SEARCH directly into YouTube app
        val searchIntent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage(PKG_YOUTUBE)
            putExtra("query", trimmed)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(searchIntent)) {
            return DeviceToolResult(
                ok = true,
                summary = "Searched YouTube for '$trimmed'.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("query" to trimmed, "target" to "youtube_app", "package" to PKG_YOUTUBE)
            )
        }

        // 2. Secondary: vnd.youtube deep link
        val encoded = Uri.encode(trimmed)
        val deepLinkIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("vnd.youtube://results?search_query=$encoded")
        ).apply {
            setPackage(PKG_YOUTUBE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(deepLinkIntent)) {
            return DeviceToolResult(
                ok = true,
                summary = "Opened YouTube search for '$trimmed'.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("query" to trimmed, "target" to "youtube_app", "package" to PKG_YOUTUBE)
            )
        }

        // 3. Fallback: browser YouTube results URL
        val webUrl = "https://www.youtube.com/results?search_query=$encoded"
        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(webUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (tryStartActivity(webIntent)) {
            DeviceToolResult(
                ok = true,
                summary = "Opened YouTube search for '$trimmed' in browser.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                fallbackApplied = true,
                data = mapOf("query" to trimmed, "target" to "browser_fallback", "url" to webUrl)
            )
        } else {
            DeviceToolResult(ok = false, summary = "Could not open YouTube or a web browser.")
        }
    }

    @SuppressLint("MissingPermission")
    override fun makeCall(target: String): DeviceToolResult {
        val raw = target.trim()
        if (raw.isEmpty()) {
            return DeviceToolResult(ok = false, summary = "Phone number or contact name is required.")
        }

        val resolved = resolvePhoneNumber(raw)
        if (resolved == null) {
            return DeviceToolResult(
                ok = false,
                summary = if (hasPermission(Manifest.permission.READ_CONTACTS)) {
                    "No contact phone number found matching '$raw'."
                } else {
                    "Cannot look up contact '$raw' because READ_CONTACTS permission is not granted. Please provide a phone number."
                }
            )
        }

        val telUri = Uri.parse("tel:${Uri.encode(resolved.number, "+")}")
        if (hasPermission(Manifest.permission.CALL_PHONE)) {
            val callIntent = Intent(Intent.ACTION_CALL, telUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val placed = runCatching {
                appContext.startActivity(callIntent)
                true
            }.getOrDefault(false)
            if (placed) {
                return DeviceToolResult(
                    ok = true,
                    summary = "Calling ${resolved.displayLabel}.",
                    tierUsed = ToolTier.TIER_1_STANDARD,
                    data = mapOf("mode" to "ACTION_CALL", "number" to resolved.number)
                )
            }
        }

        // Clean fallback to ACTION_DIAL (requires zero runtime permission)
        val dialIntent = Intent(Intent.ACTION_DIAL, telUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (tryStartActivity(dialIntent)) {
            val note = if (hasPermission(Manifest.permission.CALL_PHONE)) {
                "Opened dialer for ${resolved.displayLabel} (direct call unavailable)."
            } else {
                "Opened dialer for ${resolved.displayLabel} — tap Call to confirm (CALL_PHONE not granted)."
            }
            DeviceToolResult(
                ok = true,
                summary = note,
                tierUsed = ToolTier.TIER_1_STANDARD,
                fallbackApplied = true,
                data = mapOf("mode" to "ACTION_DIAL", "number" to resolved.number)
            )
        } else {
            DeviceToolResult(ok = false, summary = "No phone dialer app available on this device.")
        }
    }

    override fun sendSmsDraft(to: String, body: String): DeviceToolResult {
        val rawTo = to.trim()
        if (rawTo.isEmpty()) {
            return DeviceToolResult(ok = false, summary = "SMS recipient cannot be empty.")
        }

        val resolvedNumber = resolvePhoneNumber(rawTo)?.number
            ?: extractDialableDigits(rawTo)
            ?: rawTo

        val smsUri = Uri.parse("smsto:${Uri.encode(resolvedNumber, "+")}")
        val intent = Intent(Intent.ACTION_SENDTO, smsUri).apply {
            putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return if (tryStartActivity(intent)) {
            DeviceToolResult(
                ok = true,
                summary = "Opened SMS draft to $resolvedNumber ready for review.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("to" to resolvedNumber, "body_length" to body.length.toString())
            )
        } else {
            DeviceToolResult(ok = false, summary = "No SMS messaging app available to open the draft.")
        }
    }

    override fun setAlarm(hour: Int, minute: Int, label: String): DeviceToolResult {
        if (hour !in 0..23 || minute !in 0..59) {
            return DeviceToolResult(ok = false, summary = "Invalid alarm time: %02d:%02d.".format(Locale.ROOT, hour, minute))
        }

        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val formatted = "%02d:%02d".format(Locale.ROOT, hour, minute)
        return if (tryStartActivity(intent)) {
            DeviceToolResult(
                ok = true,
                summary = if (label.isNotBlank()) "Alarm prepared for $formatted ($label)." else "Alarm prepared for $formatted.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("hour" to hour.toString(), "minute" to minute.toString(), "label" to label.trim())
            )
        } else {
            DeviceToolResult(ok = false, summary = "No Clock app found to set an alarm.")
        }
    }

    override fun setTimer(seconds: Int, label: String): DeviceToolResult {
        if (seconds <= 0) {
            return DeviceToolResult(ok = false, summary = "Timer duration must be greater than 0 seconds.")
        }

        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return if (tryStartActivity(intent)) {
            DeviceToolResult(
                ok = true,
                summary = if (label.isNotBlank()) {
                    "Timer prepared for ${formatDuration(seconds)} ($label)."
                } else {
                    "Timer prepared for ${formatDuration(seconds)}."
                },
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("seconds" to seconds.toString(), "label" to label.trim())
            )
        } else {
            DeviceToolResult(ok = false, summary = "No Clock app found to start a timer.")
        }
    }

    override fun createCalendarEvent(
        title: String,
        startEpochMs: Long,
        durationMinutes: Int,
        description: String
    ): DeviceToolResult {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            return DeviceToolResult(ok = false, summary = "Calendar event title cannot be empty.")
        }
        val safeDurationMin = durationMinutes.coerceAtLeast(1)
        val beginMs = if (startEpochMs > 0L) {
            startEpochMs
        } else {
            val now = System.currentTimeMillis()
            val oneHourMs = 3_600_000L
            ((now / oneHourMs) + 1L) * oneHourMs
        }
        val endMs = beginMs + safeDurationMin * 60_000L

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, cleanTitle)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            if (description.isNotBlank()) {
                putExtra(CalendarContract.Events.DESCRIPTION, description.trim())
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return if (tryStartActivity(intent)) {
            DeviceToolResult(
                ok = true,
                summary = "Calendar event '$cleanTitle' ($safeDurationMin min) opened for review.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf(
                    "title" to cleanTitle,
                    "startEpochMs" to beginMs.toString(),
                    "durationMinutes" to safeDurationMin.toString()
                )
            )
        } else {
            DeviceToolResult(ok = false, summary = "No Calendar app available to create the event.")
        }
    }

    override fun toggleFlashlight(enabled: Boolean): DeviceToolResult {
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return DeviceToolResult(ok = false, summary = "Camera service unavailable.")

        return runCatching {
            val cameraId = findFlashCameraId(cm)
                ?: return@runCatching DeviceToolResult(ok = false, summary = "No camera flash hardware found on this device.")
            cm.setTorchMode(cameraId, enabled)
            DeviceToolResult(
                ok = true,
                summary = if (enabled) "Flashlight turned ON." else "Flashlight turned OFF.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("enabled" to enabled.toString(), "cameraId" to cameraId)
            )
        }.getOrElse { err ->
            DeviceToolResult(
                ok = false,
                summary = "Could not toggle flashlight: ${err.message ?: err.javaClass.simpleName}"
            )
        }
    }

    override fun controlVolumeOrMedia(action: String): DeviceToolResult {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return DeviceToolResult(ok = false, summary = "Audio service unavailable.")

        val normalized = action.trim().lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
        return runCatching {
            when (normalized) {
                "volume_up", "up", "louder", "raise" -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    DeviceToolResult(ok = true, summary = "Media volume turned up.", data = mapOf("action" to "volume_up"))
                }
                "volume_down", "down", "quieter", "lower" -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    DeviceToolResult(ok = true, summary = "Media volume turned down.", data = mapOf("action" to "volume_down"))
                }
                "mute", "silence" -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    DeviceToolResult(ok = true, summary = "Media volume muted.", data = mapOf("action" to "mute"))
                }
                "unmute" -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                    DeviceToolResult(ok = true, summary = "Media volume unmuted.", data = mapOf("action" to "unmute"))
                }
                "pause" -> {
                    dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE)
                    DeviceToolResult(ok = true, summary = "Sent media pause command.", data = mapOf("action" to "pause"))
                }
                "play", "resume" -> {
                    dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY)
                    DeviceToolResult(ok = true, summary = "Sent media play command.", data = mapOf("action" to "play"))
                }
                "play_pause", "toggle" -> {
                    dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    DeviceToolResult(ok = true, summary = "Toggled media playback.", data = mapOf("action" to "play_pause"))
                }
                "next", "skip" -> {
                    dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT)
                    DeviceToolResult(ok = true, summary = "Skipped to next track.", data = mapOf("action" to "next"))
                }
                "previous", "prev" -> {
                    dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                    DeviceToolResult(ok = true, summary = "Went to previous track.", data = mapOf("action" to "previous"))
                }
                "stop" -> {
                    dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_STOP)
                    DeviceToolResult(ok = true, summary = "Sent media stop command.", data = mapOf("action" to "stop"))
                }
                else -> DeviceToolResult(ok = false, summary = "Unsupported media/volume action: '$action'.")
            }
        }.getOrElse { err ->
            DeviceToolResult(ok = false, summary = "Audio/media control failed: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    override fun prepareMessage(platform: String, contactOrPhone: String, text: String): DeviceToolResult {
        val plat = platform.trim().lowercase(Locale.ROOT)
        val recipient = contactOrPhone.trim()
        val message = text.trim()
        if (message.isEmpty()) {
            return DeviceToolResult(ok = false, summary = "Message text cannot be empty.")
        }

        return when (plat) {
            "whatsapp", "wa" -> prepareWhatsAppMessage(recipient, message)
            "telegram", "tg" -> prepareTelegramMessage(recipient, message)
            "instagram", "ig", "insta" -> prepareInstagramMessage(message)
            else -> DeviceToolResult(ok = false, summary = "Unsupported messaging platform: '$platform'. Use whatsapp, telegram, or instagram.")
        }
    }

    private fun prepareWhatsAppMessage(recipient: String, text: String): DeviceToolResult {
        val resolvedPhone = if (recipient.isNotEmpty()) resolvePhoneNumber(recipient)?.number else null
        val waDigits = resolvedPhone?.filter { it.isDigit() }?.takeIf { it.length >= 6 }

        if (waDigits != null) {
            val waUri = Uri.parse("https://wa.me/$waDigits?text=${Uri.encode(text)}")
            val appIntent = Intent(Intent.ACTION_VIEW, waUri).apply {
                setPackage(PKG_WHATSAPP)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(appIntent)) {
                return DeviceToolResult(
                    ok = true,
                    summary = "Prepared WhatsApp chat draft to $waDigits.",
                    tierUsed = ToolTier.TIER_1_STANDARD,
                    data = mapOf("platform" to "whatsapp", "package" to PKG_WHATSAPP, "recipient" to waDigits)
                )
            }
            val genericIntent = Intent(Intent.ACTION_VIEW, waUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (tryStartActivity(genericIntent)) {
                return DeviceToolResult(
                    ok = true,
                    summary = "Opened wa.me draft link for $waDigits.",
                    tierUsed = ToolTier.TIER_1_STANDARD,
                    fallbackApplied = true,
                    data = mapOf("platform" to "whatsapp", "package" to PKG_WHATSAPP, "recipient" to waDigits)
                )
            }
        }

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage(PKG_WHATSAPP)
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(shareIntent)) {
            DeviceToolResult(
                ok = true,
                summary = if (recipient.isNotEmpty()) {
                    "Opened WhatsApp share picker with your message (select '$recipient')."
                } else {
                    "Opened WhatsApp share picker with your message."
                },
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("platform" to "whatsapp", "package" to PKG_WHATSAPP)
            )
        } else {
            DeviceToolResult(ok = false, summary = "WhatsApp is not installed or could not be opened.")
        }
    }

    private fun prepareTelegramMessage(recipient: String, text: String): DeviceToolResult {
        val encodedText = Uri.encode(text)
        val cleanHandle = recipient.removePrefix("@").trim()
        val looksLikeUsername = cleanHandle.matches(Regex("""^[A-Za-z][A-Za-z0-9_]{3,31}$"""))

        if (looksLikeUsername) {
            val resolveIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("tg://resolve?domain=${Uri.encode(cleanHandle)}&text=$encodedText")
            ).apply {
                setPackage(PKG_TELEGRAM)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(resolveIntent)) {
                return DeviceToolResult(
                    ok = true,
                    summary = "Prepared Telegram draft for @$cleanHandle.",
                    tierUsed = ToolTier.TIER_1_STANDARD,
                    data = mapOf("platform" to "telegram", "package" to PKG_TELEGRAM, "recipient" to cleanHandle)
                )
            }
        }

        val msgIntent = Intent(Intent.ACTION_VIEW, Uri.parse("tg://msg?text=$encodedText")).apply {
            setPackage(PKG_TELEGRAM)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(msgIntent)) {
            return DeviceToolResult(
                ok = true,
                summary = "Prepared Telegram message draft.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("platform" to "telegram", "package" to PKG_TELEGRAM)
            )
        }

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage(PKG_TELEGRAM)
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(shareIntent)) {
            DeviceToolResult(
                ok = true,
                summary = "Opened Telegram share sheet with your message.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("platform" to "telegram", "package" to PKG_TELEGRAM)
            )
        } else {
            DeviceToolResult(ok = false, summary = "Telegram is not installed or could not be opened.")
        }
    }

    private fun prepareInstagramMessage(text: String): DeviceToolResult {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage(PKG_INSTAGRAM)
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(shareIntent)) {
            DeviceToolResult(
                ok = true,
                summary = "Opened Instagram share sheet with your draft message (choose recipient to send).",
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("platform" to "instagram", "package" to PKG_INSTAGRAM)
            )
        } else {
            DeviceToolResult(ok = false, summary = "Instagram is not installed or could not be opened.")
        }
    }

    override fun openConnectivityPanel(target: String): DeviceToolResult {
        val normalized = target.trim().lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
        val (primaryAction, fallbackAction, label) = when (normalized) {
            "wifi" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Triple(Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS, "Wi-Fi")
                } else {
                    Triple(Settings.ACTION_WIFI_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS, "Wi-Fi")
                }
            }
            "internet", "mobile_data", "data", "cellular" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Triple(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, Settings.ACTION_WIRELESS_SETTINGS, "Internet")
                } else {
                    Triple(Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_SETTINGS, "Internet")
                }
            }
            "bluetooth", "bt" -> Triple(Settings.ACTION_BLUETOOTH_SETTINGS, Settings.ACTION_SETTINGS, "Bluetooth")
            "location", "gps" -> Triple(Settings.ACTION_LOCATION_SOURCE_SETTINGS, Settings.ACTION_SETTINGS, "Location")
            "nfc" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Triple(Settings.Panel.ACTION_NFC, Settings.ACTION_NFC_SETTINGS, "NFC")
                } else {
                    Triple(Settings.ACTION_NFC_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS, "NFC")
                }
            }
            "volume", "sound" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Triple(Settings.Panel.ACTION_VOLUME, Settings.ACTION_SOUND_SETTINGS, "Volume")
                } else {
                    Triple(Settings.ACTION_SOUND_SETTINGS, Settings.ACTION_SETTINGS, "Volume")
                }
            }
            "airplane", "flight_mode" -> Triple(Settings.ACTION_AIRPLANE_MODE_SETTINGS, Settings.ACTION_SETTINGS, "Airplane Mode")
            else -> return DeviceToolResult(
                ok = false,
                summary = "Unsupported connectivity target: '$target'. Use wifi, internet, bluetooth, location, nfc, volume, or airplane."
            )
        }

        val primaryIntent = Intent(primaryAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStartActivity(primaryIntent)) {
            return DeviceToolResult(
                ok = true,
                summary = "Opened $label panel/settings.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                data = mapOf("target" to normalized, "action" to primaryAction)
            )
        }

        val fallbackIntent = Intent(fallbackAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (tryStartActivity(fallbackIntent)) {
            DeviceToolResult(
                ok = true,
                summary = "Opened $label settings.",
                tierUsed = ToolTier.TIER_1_STANDARD,
                fallbackApplied = true,
                data = mapOf("target" to normalized, "action" to fallbackAction)
            )
        } else {
            DeviceToolResult(ok = false, summary = "Could not open $label settings on this device.")
        }
    }

    private fun specialShortcutIntent(lowerLabel: String): Intent? {
        val intent = when (lowerLabel) {
            "settings", "system settings" -> Intent(Settings.ACTION_SETTINGS)
            "camera" -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            "clock", "alarms", "alarm" -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
            "phone", "dialer" -> Intent(Intent.ACTION_DIAL)
            "contacts" -> Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI)
            "messages", "sms", "messaging" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING)
            "calculator" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR)
            "gallery", "photos" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY)
            "files", "file manager" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_FILES)
            } else {
                null
            }
            else -> null
        }
        return intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun findFlashCameraId(cm: CameraManager): String? {
        var fallbackId: String? = null
        for (id in cm.cameraIdList) {
            val chars = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            if (!hasFlash) continue
            if (chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                return id
            }
            if (fallbackId == null) fallbackId = id
        }
        return fallbackId
    }

    private fun dispatchMediaKey(am: AudioManager, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private data class ResolvedPhone(val number: String, val displayLabel: String)

    private fun resolvePhoneNumber(rawTarget: String): ResolvedPhone? {
        val direct = extractDialableDigits(rawTarget)
        if (direct != null) {
            return ResolvedPhone(number = direct, displayLabel = direct)
        }
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) return null

        val query = rawTarget.trim()
        return runCatching {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$query%"),
                null
            )?.use { cursor ->
                var firstMatch: ResolvedPhone? = null
                val lowerQuery = query.lowercase(Locale.ROOT)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0)?.trim().orEmpty()
                    val num = cursor.getString(1)?.let { extractDialableDigits(it) } ?: continue
                    val candidate = ResolvedPhone(number = num, displayLabel = "$name ($num)")
                    if (name.lowercase(Locale.ROOT) == lowerQuery) {
                        return@use candidate
                    }
                    if (firstMatch == null) firstMatch = candidate
                }
                firstMatch
            }
        }.getOrNull()
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    private fun tryStartActivity(intent: Intent): Boolean {
        return try {
            appContext.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun queryIntentActivitiesCompat(pm: PackageManager, intent: Intent) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }

    private fun getInstalledApplicationsCompat(pm: PackageManager) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(0)
        }

    private data class AppCandidate(
        val label: String,
        val packageName: String,
        val score: Int
    )

    companion object {
        const val PKG_YOUTUBE = "com.google.android.youtube"
        const val PKG_WHATSAPP = "com.whatsapp"
        const val PKG_TELEGRAM = "org.telegram.messenger"
        const val PKG_INSTAGRAM = "com.instagram.android"

        private val PHONE_LIKE_REGEX = Regex("""^[+\d\s().\-]{3,}$""")

        private val KNOWN_APP_PACKAGES = mapOf(
            "youtube" to PKG_YOUTUBE,
            "whatsapp" to PKG_WHATSAPP,
            "telegram" to PKG_TELEGRAM,
            "instagram" to PKG_INSTAGRAM,
            "chrome" to "com.android.chrome",
            "gmail" to "com.google.android.gm",
            "maps" to "com.google.android.apps.maps",
            "google maps" to "com.google.android.apps.maps",
            "spotify" to "com.spotify.music",
            "play store" to "com.android.vending"
        )

        internal fun extractDialableDigits(raw: String): String? {
            val trimmed = raw.trim()
            if (!PHONE_LIKE_REGEX.matches(trimmed)) return null
            val hasLeadingPlus = trimmed.startsWith("+")
            val digits = trimmed.filter { it.isDigit() }
            if (digits.length < 3) return null
            return if (hasLeadingPlus) "+$digits" else digits
        }

        internal fun formatDuration(totalSeconds: Int): String {
            val h = totalSeconds / 3600
            val m = (totalSeconds % 3600) / 60
            val s = totalSeconds % 60
            return buildList {
                if (h > 0) add("${h}h")
                if (m > 0) add("${m}m")
                if (s > 0 || isEmpty()) add("${s}s")
            }.joinToString(" ")
        }

        internal fun fuzzyMatchScore(rawQuery: String, appLabel: String, packageName: String): Int {
            val query = rawQuery.trim().lowercase(Locale.ROOT)
            val label = appLabel.trim().lowercase(Locale.ROOT)
            val pkg = packageName.trim().lowercase(Locale.ROOT)
            val lastSegment = pkg.substringAfterLast('.')
            if (query.isEmpty()) return 0

            return when {
                label == query -> 100
                pkg == query || lastSegment == query -> 95
                label.startsWith(query) -> 85
                label.split(' ', '-', '_').any { it.startsWith(query) } -> 75
                label.contains(query) -> 65
                pkg.contains(query) -> 50
                else -> {
                    val maxLen = maxOf(query.length, label.length).coerceAtLeast(1)
                    val dist = levenshtein(query, label)
                    val similarity = 1.0 - (dist.toDouble() / maxLen.toDouble())
                    if (similarity >= 0.70) (similarity * 60.0).toInt() else 0
                }
            }
        }

        private fun levenshtein(a: String, b: String): Int {
            if (a == b) return 0
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length
            val prev = IntArray(b.length + 1) { it }
            val curr = IntArray(b.length + 1)
            for (i in a.indices) {
                curr[0] = i + 1
                for (j in b.indices) {
                    val cost = if (a[i] == b[j]) 0 else 1
                    curr[j + 1] = min(
                        min(curr[j] + 1, prev[j + 1] + 1),
                        prev[j] + cost
                    )
                }
                curr.copyInto(prev)
            }
            return prev[b.length]
        }
    }
}
