package io.github.kanhaiyamisra.jarvis.settings

import java.text.NumberFormat
import java.util.Locale

/**
 * Warning severity displayed beneath the unlimited numeric context window input.
 * NEVER blocks or clamps a valid positive integer typed by the user.
 */
enum class ContextWarningLevel {
    NONE,
    AMBER_TIGHT,
    RED_OOM_RISK
}

/**
 * Result of parsing the user's numeric context window text input.
 * Blank input resolves to Auto Safe (`tokens = null`, `isAutoSafe = true`).
 */
data class ContextParseResult(
    val isValid: Boolean,
    val tokens: Int?,
    val isAutoSafe: Boolean,
    val errorMessage: String? = null
)

/**
 * Risk assessment comparing a requested context size against computed safe/hard limits.
 */
data class ContextAssessment(
    val effectiveTokens: Int,
    val safeRecommended: Int,
    val hardCrashCeiling: Int,
    val estimatedKvBytes: Long,
    val warningLevel: ContextWarningLevel,
    val warningMessage: String? = null
)

/**
 * Pure-JVM helpers for unlimited context window parsing, over-Safe-Max warning tiers,
 * formatting, and API key masking.
 */
object SettingsLogic {

    /** Quick-select preset chips displayed under the unlimited numeric input box. */
    val CONTEXT_PRESETS: List<Pair<String, Int?>> = listOf(
        "Auto Safe" to null,
        "8k" to 8192,
        "16k" to 16384,
        "32k" to 32768,
        "64k" to 65536,
        "128k" to 131072
    )

    /**
     * Parses a numeric context window input with **ZERO upper cap and ZERO clamping**.
     * - Blank string -> valid Auto Safe mode (`tokens = null`).
     * - Any positive integer (`1..Int.MAX_VALUE`) -> accepted verbatim (e.g., `65536`, `131072`, `524288`).
     * - Zero, negative, non-numeric, or overflowing text -> rejected cleanly with error message.
     */
    fun parseUnlimitedContextInput(raw: String): ContextParseResult {
        val cleaned = raw.trim().replace(",", "").replace("_", "")
        if (cleaned.isEmpty()) {
            return ContextParseResult(
                isValid = true,
                tokens = null,
                isAutoSafe = true
            )
        }

        if (!cleaned.all { it.isDigit() }) {
            return ContextParseResult(
                isValid = false,
                tokens = null,
                isAutoSafe = false,
                errorMessage = "Enter a positive integer (e.g., 4096, 16384, 65536, 131072)."
            )
        }

        val parsed = cleaned.toIntOrNull()
        if (parsed == null || parsed <= 0) {
            return ContextParseResult(
                isValid = false,
                tokens = null,
                isAutoSafe = false,
                errorMessage = if (parsed != null && parsed <= 0) {
                    "Context length must be greater than 0 tokens (leave blank for Auto Safe)."
                } else {
                    "Value exceeds supported 32-bit integer range."
                }
            )
        }

        return ContextParseResult(
            isValid = true,
            tokens = parsed,
            isAutoSafe = false
        )
    }

    /**
     * Classifies RAM risk level for [requestedTokens] without blocking or modifying it.
     */
    fun assessContextRisk(
        requestedTokens: Int,
        safeRecommended: Int,
        hardCrashCeiling: Int,
        estimatedKvBytes: Long
    ): ContextAssessment {
        val kvText = formatBytes(estimatedKvBytes)
        val (level, message) = when {
            safeRecommended <= 0 -> {
                ContextWarningLevel.RED_OOM_RISK to
                    "OOM Risk: Insufficient free RAM for safe loading. Requested ${formatTokenCount(requestedTokens)} ctx (~$kvText KV) may be killed by Android LMKD."
            }
            requestedTokens <= safeRecommended -> {
                ContextWarningLevel.NONE to null
            }
            hardCrashCeiling > 0 && requestedTokens <= hardCrashCeiling -> {
                ContextWarningLevel.AMBER_TIGHT to
                    "Tight Fit: ${formatTokenCount(requestedTokens)} exceeds Recommended Safe Max (${formatTokenCount(safeRecommended)}). Estimated KV: ~$kvText. Close background apps & keep Disk KV ON."
            }
            else -> {
                val ceilingLabel = if (hardCrashCeiling > 0) formatTokenCount(hardCrashCeiling) else formatTokenCount(safeRecommended)
                ContextWarningLevel.RED_OOM_RISK to
                    "OOM Risk: ${formatTokenCount(requestedTokens)} exceeds safe ceiling ($ceilingLabel). Estimated KV: ~$kvText. Allowed as requested, but Android may terminate the engine under RAM pressure."
            }
        }

        return ContextAssessment(
            effectiveTokens = requestedTokens,
            safeRecommended = safeRecommended,
            hardCrashCeiling = hardCrashCeiling,
            estimatedKvBytes = estimatedKvBytes,
            warningLevel = level,
            warningMessage = message
        )
    }

    fun formatTokenCount(tokens: Int): String =
        NumberFormat.getIntegerInstance(Locale.US).format(tokens)

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val gib = bytes / (1024.0 * 1024.0 * 1024.0)
        val mib = bytes / (1024.0 * 1024.0)
        return when {
            gib >= 1.0 -> "%.2f GiB".format(Locale.US, gib)
            mib >= 1.0 -> "%.0f MiB".format(Locale.US, mib)
            else -> "%.0f KiB".format(Locale.US, bytes / 1024.0)
        }
    }

    fun maskApiKey(key: String): String {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.length <= 8) return "••••••••"
        return "${trimmed.take(3)}••••••••${trimmed.takeLast(4)}"
    }
}
