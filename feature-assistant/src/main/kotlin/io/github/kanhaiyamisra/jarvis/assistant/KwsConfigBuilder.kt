package io.github.kanhaiyamisra.jarvis.assistant

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Computed Sherpa-ONNX keyword spotter thresholds and boost scores for a given sensitivity.
 * Higher [sensitivity] produces a lower detection threshold (easier to trigger) and higher boost score.
 */
data class KwsThresholds(
    val sensitivity: Float,
    val baseThreshold: Float,
    val singleWordThreshold: Float,
    val boostScore: Float,
    val singleWordBoostScore: Float
)

/**
 * User-configurable wake phrase toggles and sensitivity matching persisted [io.github.kanhaiyamisra.jarvis.common.model.JarvisPreferences].
 * Note: single-word "Jarvis" defaults to OFF due to higher false-trigger risk.
 */
data class KwsPhraseConfig(
    val heyJarvis: Boolean = true,
    val okayJarvis: Boolean = true,
    val jarvis: Boolean = false,
    val sensitivity: Float = DEFAULT_SENSITIVITY,
    val secondPassVerify: Boolean = true
) {
    val hasAnyPhraseEnabled: Boolean
        get() = heyJarvis || okayJarvis || jarvis

    val primaryPromptPhrase: String
        get() = when {
            heyJarvis -> PHRASE_HEY_JARVIS
            okayJarvis -> PHRASE_OKAY_JARVIS
            jarvis -> PHRASE_JARVIS
            else -> PHRASE_HEY_JARVIS
        }

    companion object {
        const val DEFAULT_SENSITIVITY = 0.65f
        const val PHRASE_HEY_JARVIS = "Hey Jarvis"
        const val PHRASE_OKAY_JARVIS = "Okay Jarvis"
        const val PHRASE_JARVIS = "Jarvis"
    }
}

/**
 * Builds `keywords.txt` content for the bundled `sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01-mobile` model.
 *
 * Every BPE token below has been verified against `src/main/assets/kws/tokens.txt`:
 * - `▁HE` (49), `Y` (17), `▁JA` (424), `R` (24), `V` (97), `IS` (187), `▁OKAY` (472).
 */
object KwsConfigBuilder {

    const val MIN_SENSITIVITY = 0.10f
    const val MAX_SENSITIVITY = 0.99f
    const val SINGLE_WORD_THRESHOLD_PENALTY = 0.18f

    const val BPE_HEY_JARVIS = "▁HE Y ▁JA R V IS"
    const val BPE_OKAY_JARVIS = "▁OKAY ▁JA R V IS"
    const val BPE_JARVIS = "▁JA R V IS"

    const val TAG_HEY_JARVIS = "Hey_Jarvis"
    const val TAG_OKAY_JARVIS = "Okay_Jarvis"
    const val TAG_JARVIS = "Jarvis"

    fun computeThresholds(sensitivity: Float): KwsThresholds {
        val clamped = sensitivity.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY)
        val normalized = (clamped - MIN_SENSITIVITY) / (MAX_SENSITIVITY - MIN_SENSITIVITY)

        // Strict (0.10) -> 0.50, Balanced (0.55) -> ~0.31, Default (0.65) -> ~0.27, Sensitive (0.99) -> 0.12
        val baseThreshold = round3(0.50f - normalized * 0.38f)
        // Single-word "Jarvis" gets a +0.18 stricter threshold to minimize accidental TV/speech wakeups.
        val singleWordThreshold = round3((baseThreshold + SINGLE_WORD_THRESHOLD_PENALTY).coerceAtMost(0.95f))

        // Higher sensitivity increases context-graph boost moderately.
        val boostScore = round2(1.00f + normalized * 1.20f)
        val singleWordBoostScore = round2((boostScore - 0.30f).coerceAtLeast(0.80f))

        return KwsThresholds(
            sensitivity = round2(clamped),
            baseThreshold = baseThreshold,
            singleWordThreshold = singleWordThreshold,
            boostScore = boostScore,
            singleWordBoostScore = singleWordBoostScore
        )
    }

    /**
     * Produces sherpa-onnx `keywords.txt` lines using US decimal formatting and space-free `@` tags.
     */
    fun buildKeywordsFileContent(
        heyJarvis: Boolean = true,
        okayJarvis: Boolean = true,
        jarvis: Boolean = false,
        sensitivity: Float = KwsPhraseConfig.DEFAULT_SENSITIVITY
    ): String {
        val t = computeThresholds(sensitivity)
        val lines = buildList {
            if (heyJarvis) {
                add(formatLine(BPE_HEY_JARVIS, t.boostScore, t.baseThreshold, TAG_HEY_JARVIS))
            }
            if (okayJarvis) {
                add(formatLine(BPE_OKAY_JARVIS, t.boostScore, t.baseThreshold, TAG_OKAY_JARVIS))
            }
            if (jarvis) {
                add(formatLine(BPE_JARVIS, t.singleWordBoostScore, t.singleWordThreshold, TAG_JARVIS))
            }
        }
        return if (lines.isEmpty()) "" else lines.joinToString(separator = "\n", postfix = "\n")
    }

    fun buildKeywordsFileContent(config: KwsPhraseConfig): String = buildKeywordsFileContent(
        heyJarvis = config.heyJarvis,
        okayJarvis = config.okayJarvis,
        jarvis = config.jarvis,
        sensitivity = config.sensitivity
    )

    /**
     * Maps raw keyword output (tag or BPE sequence) from `KeywordSpotterResult.keyword` back to user-facing text.
     */
    fun decodePhraseLabel(rawKeyword: String): String {
        val cleaned = rawKeyword.trim().removePrefix("@")
        return when {
            cleaned.equals(TAG_HEY_JARVIS, ignoreCase = true) ||
                cleaned.equals(BPE_HEY_JARVIS, ignoreCase = false) ||
                cleaned.equals("Hey Jarvis", ignoreCase = true) -> KwsPhraseConfig.PHRASE_HEY_JARVIS

            cleaned.equals(TAG_OKAY_JARVIS, ignoreCase = true) ||
                cleaned.equals(BPE_OKAY_JARVIS, ignoreCase = false) ||
                cleaned.equals("Okay Jarvis", ignoreCase = true) -> KwsPhraseConfig.PHRASE_OKAY_JARVIS

            cleaned.equals(TAG_JARVIS, ignoreCase = true) ||
                cleaned.equals(BPE_JARVIS, ignoreCase = false) -> KwsPhraseConfig.PHRASE_JARVIS

            else -> cleaned.replace('_', ' ').ifBlank { KwsPhraseConfig.PHRASE_HEY_JARVIS }
        }
    }

    fun sensitivityTierLabel(sensitivity: Float): String = when {
        sensitivity < 0.38f -> "Strict"
        sensitivity <= 0.72f -> "Balanced"
        else -> "Sensitive"
    }

    private fun formatLine(bpeTokens: String, boost: Float, threshold: Float, tag: String): String {
        val boostText = String.format(Locale.US, "%.2f", boost)
        val thresholdText = String.format(Locale.US, "%.3f", threshold)
        return "$bpeTokens :$boostText #$thresholdText @$tag"
    }

    private fun round2(value: Float): Float = (value * 100f).roundToInt() / 100f
    private fun round3(value: Float): Float = (value * 1000f).roundToInt() / 1000f
}
