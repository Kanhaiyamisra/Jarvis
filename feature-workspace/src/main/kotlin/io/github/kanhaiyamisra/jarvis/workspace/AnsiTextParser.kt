package io.github.kanhaiyamisra.jarvis.workspace

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

/**
 * Lightweight ANSI SGR (16-color, bright, 256-color, 24-bit truecolor, bold, dim, reset)
 * parser rendering real terminal / Pi CLI TUI colors inside Jetpack Compose.
 */
object AnsiTextParser {

    private val SGR_REGEX = Regex("\u001B\\[([0-9;]*)m")

    private val STANDARD_COLORS = arrayOf(
        Color(0xFF1F2328), // 0 Black
        Color(0xFFF85149), // 1 Red
        Color(0xFF3FB950), // 2 Green
        Color(0xFFD29922), // 3 Yellow
        Color(0xFF58A6FF), // 4 Blue
        Color(0xFFBC8CFF), // 5 Magenta
        Color(0xFF39C5CF), // 6 Cyan
        Color(0xFFE6EDF3)  // 7 White
    )

    private val BRIGHT_COLORS = arrayOf(
        Color(0xFF6E7681), // 8 Bright Black
        Color(0xFFFF7B72), // 9 Bright Red
        Color(0xFF56D364), // 10 Bright Green
        Color(0xFFE3B341), // 11 Bright Yellow
        Color(0xFF79C0FF), // 12 Bright Blue
        Color(0xFFD2A8FF), // 13 Bright Magenta
        Color(0xFF56D4DD), // 14 Bright Cyan
        Color(0xFFFFFFFF)  // 15 Bright White
    )

    fun parse(input: String, defaultColor: Color): AnnotatedString = buildAnnotatedString {
        var curFg: Color = defaultColor
        var curBg: Color? = null
        var bold = false
        var dim = false
        var lastIdx = 0

        for (match in SGR_REGEX.findAll(input)) {
            if (match.range.first > lastIdx) {
                val seg = input.substring(lastIdx, match.range.first)
                val styleColor = if (dim) curFg.copy(alpha = 0.65f) else curFg
                pushStyle(
                    SpanStyle(
                        color = styleColor,
                        background = curBg ?: Color.Unspecified,
                        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal
                    )
                )
                append(seg)
                pop()
            }

            val codesRaw = match.groupValues[1]
            val codes = if (codesRaw.isEmpty()) listOf(0) else codesRaw.split(';').mapNotNull { it.toIntOrNull() }
            var i = 0
            while (i < codes.size) {
                when (val c = codes[i]) {
                    0 -> { curFg = defaultColor; curBg = null; bold = false; dim = false }
                    1 -> bold = true
                    2 -> dim = true
                    22 -> { bold = false; dim = false }
                    39 -> curFg = defaultColor
                    49 -> curBg = null
                    in 30..37 -> curFg = STANDARD_COLORS[c - 30]
                    in 90..97 -> curFg = BRIGHT_COLORS[c - 90]
                    in 40..47 -> curBg = STANDARD_COLORS[c - 40].copy(alpha = 0.35f)
                    in 100..107 -> curBg = BRIGHT_COLORS[c - 100].copy(alpha = 0.35f)
                    38, 48 -> {
                        val isFg = c == 38
                        val mode = codes.getOrNull(i + 1)
                        if (mode == 5 && i + 2 < codes.size) {
                            val col = xterm256(codes[i + 2])
                            if (isFg) curFg = col else curBg = col.copy(alpha = 0.35f)
                            i += 2
                        } else if (mode == 2 && i + 4 < codes.size) {
                            val col = Color(
                                red = codes[i + 2].coerceIn(0, 255),
                                green = codes[i + 3].coerceIn(0, 255),
                                blue = codes[i + 4].coerceIn(0, 255)
                            )
                            if (isFg) curFg = col else curBg = col.copy(alpha = 0.35f)
                            i += 4
                        }
                    }
                }
                i++
            }
            lastIdx = match.range.last + 1
        }

        if (lastIdx < input.length) {
            val seg = input.substring(lastIdx)
            val styleColor = if (dim) curFg.copy(alpha = 0.65f) else curFg
            pushStyle(
                SpanStyle(
                    color = styleColor,
                    background = curBg ?: Color.Unspecified,
                    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal
                )
            )
            append(seg)
            pop()
        }
    }

    private fun xterm256(idx: Int): Color = when {
        idx in 0..7 -> STANDARD_COLORS[idx]
        idx in 8..15 -> BRIGHT_COLORS[idx - 8]
        idx in 16..231 -> {
            val v = idx - 16
            val r = (v / 36) * 51
            val g = ((v / 6) % 6) * 51
            val b = (v % 6) * 51
            Color(r, g, b)
        }
        idx in 232..255 -> {
            val gray = 8 + (idx - 232) * 10
            Color(gray, gray, gray)
        }
        else -> Color(0xFFE6EDF3)
    }
}
