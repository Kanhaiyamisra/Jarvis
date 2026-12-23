package io.github.kanhaiyamisra.jarvis.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Launch
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kanhaiyamisra.jarvis.common.theme.JarvisColors
import kotlin.math.PI
import kotlin.math.sin

private val OverlaySheetBg = Color(0xFF181B22)
private val OverlayCardBg = Color(0xFF1F232C)
private val OverlayCardBorder = Color(0xFF2E3440)
private val OverlayInputBg = Color(0xFF252933)
private val OverlayInputBorder = Color(0xFF343A46)
private val OverlayCloseBg = Color(0xFF2B303B)
private val OverlayTextPrimary = Color(0xFFF3F4F6)
private val OverlayTextMuted = Color(0xFF9CA3AF)
private val OverlayTealBright = Color(0xFF2DD4BF)
private val OverlayTealTextDark = Color(0xFF052E2B)

/**
 * Gemini-style translucent Assistant Overlay matching `docs/mockups/02_assistant_bottom_bar_dark.jpg`.
 * Shared identically by both [JarvisVoiceInteractionSession] and [AssistantOverlayActivity].
 */
@Composable
fun AssistantOverlayUi(
    state: AssistantUiState,
    onDismiss: () -> Unit,
    onSubmitQuery: (String) -> Unit,
    onMicClick: () -> Unit,
    onConfirmAction: (String) -> Unit,
    onCancelAction: (String) -> Unit,
    onExpandToApp: () -> Unit,
    onOpenModelStore: () -> Unit,
    modifier: Modifier = Modifier
) {
    var inputText by remember { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current

    val infiniteTransition = rememberInfiniteTransition(label = "assistant_glow")
    val glowPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "glow_phase"
    )
    val waveTick by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave_tick"
    )
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "mic_pulse"
    )

    Box(modifier = modifier.fillMaxSize()) {
        // Upper ~65% translucent dark scrim with tap-to-dismiss
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        )

        // Bottom ~35% docked rounded dark sheet with glowing Electric Teal -> Indigo top arc border
        val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .heightIn(min = 272.dp)
                .imePadding()
                .clip(sheetShape)
                .background(OverlaySheetBg)
                .drawWithContent {
                    drawContent()
                    val cornerPx = 28.dp.toPx()
                    val topStroke = 3.dp.toPx()
                    val glowStroke = 10.dp.toPx()
                    val arcPath = Path().apply {
                        moveTo(0f, cornerPx)
                        quadraticTo(0f, 0f, cornerPx, 0f)
                        lineTo(size.width - cornerPx, 0f)
                        quadraticTo(size.width, 0f, size.width, cornerPx)
                    }
                    val shift = (glowPhase - 0.5f) * size.width * 0.45f
                    val borderBrush = Brush.linearGradient(
                        colors = listOf(
                            JarvisColors.TealDark,
                            OverlayTealBright,
                            JarvisColors.Indigo,
                            JarvisColors.TealDark
                        ),
                        start = Offset(shift, 0f),
                        end = Offset(size.width + shift, 0f)
                    )
                    // Soft halo
                    drawPath(
                        path = arcPath,
                        brush = borderBrush,
                        alpha = 0.28f,
                        style = Stroke(width = glowStroke, cap = StrokeCap.Round)
                    )
                    // Crisp Electric Teal -> Indigo top border
                    drawPath(
                        path = arcPath,
                        brush = borderBrush,
                        alpha = 0.95f,
                        style = Stroke(width = topStroke, cap = StrokeCap.Round)
                    )
                }
                .navigationBarsPadding()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {} // Swallow taps inside the sheet
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                // Drag handle
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0xFF525866))
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Header row: tiny teal model pill + optional cold-load latency + close ×
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isActiveModel = state.isLlmLoaded ||
                            state.status == AssistantStatus.LOADING_MODEL ||
                            state.status == AssistantStatus.THINKING
                        val pillBg = if (isActiveModel) OverlayTealBright else Color(0xFF1E3A38)
                        val pillFg = if (isActiveModel) OverlayTealTextDark else OverlayTealBright

                        Surface(
                            color = pillBg,
                            shape = RoundedCornerShape(100.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (state.status == AssistantStatus.LOADING_MODEL || state.status == AssistantStatus.THINKING) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(11.dp),
                                        strokeWidth = 1.8.dp,
                                        color = pillFg
                                    )
                                }
                                Text(
                                    text = state.activeModelPill,
                                    color = pillFg,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        state.coldLoadLatencyMs?.takeIf { state.isLlmLoaded }?.let { ms ->
                            val seconds = String.format(java.util.Locale.US, "%.1fs", ms / 1000f)
                            Text(
                                text = seconds,
                                color = OverlayTextMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(OverlayCloseBg)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close assistant overlay",
                            tint = OverlayTextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Live speech waveform when listening / processing
                AnimatedVisibility(
                    visible = state.status == AssistantStatus.LISTENING ||
                        state.status == AssistantStatus.SPEAKING ||
                        state.status == AssistantStatus.THINKING,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    CompactVoiceWaveform(
                        amplitude = when (state.status) {
                            AssistantStatus.LISTENING -> state.voiceAmplitude.coerceAtLeast(0.18f)
                            AssistantStatus.SPEAKING -> 0.55f
                            AssistantStatus.THINKING -> 0.30f
                            else -> 0.08f
                        },
                        waveTick = waveTick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                    )
                }

                // Recognized transcript headline
                val headline = when {
                    state.partialTranscript.isNotBlank() -> state.partialTranscript
                    state.transcript.isNotBlank() -> state.transcript
                    state.status == AssistantStatus.LISTENING -> "Listening…"
                    state.status == AssistantStatus.LOADING_MODEL -> "Waking assistant model…"
                    else -> "How can I help?"
                }
                Text(
                    text = headline,
                    color = OverlayTextPrimary,
                    fontSize = 21.sp,
                    lineHeight = 27.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )

                // Reply text or error hint
                val bodyText = when {
                    !state.errorMessage.isNullOrBlank() -> state.errorMessage
                    state.replyText.isNotBlank() -> state.replyText
                    else -> null
                }
                if (!bodyText.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = bodyText,
                        color = if (!state.errorMessage.isNullOrBlank()) JarvisColors.Amber else OverlayTextMuted,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // No-model fallback CTA pill pointing straight to Store -> Fast Assistant
                if (state.missingModelHint != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        color = Color(0xFF1E3A38),
                        shape = RoundedCornerShape(100.dp),
                        border = BorderStroke(1.dp, JarvisColors.TealDark.copy(alpha = 0.6f)),
                        modifier = Modifier.clickable(onClick = onOpenModelStore)
                    ) {
                        Text(
                            text = state.missingModelHint,
                            color = OverlayTealBright,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }

                // Compact action cards (executed checkmarks + WhatsApp Send/Cancel previews)
                if (state.actionCards.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        state.actionCards.forEach { card ->
                            OverlayActionCard(
                                card = card,
                                onConfirm = { onConfirmAction(card.id) },
                                onCancel = { onCancelAction(card.id) },
                                modifier = Modifier.widthIn(min = 160.dp, max = 230.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Slim Gemini-style "Ask Jarvis..." pill + glowing Mic/Send button + Expand icon
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .clip(RoundedCornerShape(27.dp))
                        .background(OverlayInputBg)
                        .border(1.dp, OverlayInputBorder, RoundedCornerShape(27.dp))
                        .padding(start = 18.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (inputText.isEmpty()) {
                            Text(
                                text = "Ask Jarvis...",
                                color = OverlayTextMuted,
                                fontSize = 15.sp
                            )
                        }
                        BasicTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = OverlayTextPrimary,
                                fontSize = 15.sp
                            ),
                            cursorBrush = SolidColor(OverlayTealBright),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    val q = inputText.trim()
                                    if (q.isNotEmpty()) {
                                        inputText = ""
                                        keyboard?.hide()
                                        onSubmitQuery(q)
                                    }
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    val isListening = state.status == AssistantStatus.LISTENING
                    if (inputText.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(JarvisColors.TealDark)
                                .clickable {
                                    val q = inputText.trim()
                                    if (q.isNotEmpty()) {
                                        inputText = ""
                                        keyboard?.hide()
                                        onSubmitQuery(q)
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send query",
                                tint = OverlayTealTextDark,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier.size(42.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isListening) {
                                Box(
                                    modifier = Modifier
                                        .size((38f * pulseScale).dp)
                                        .clip(CircleShape)
                                        .background(JarvisColors.TealDark.copy(alpha = 0.35f))
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(
                                            colors = listOf(OverlayTealBright, JarvisColors.TealDark)
                                        )
                                    )
                                    .clickable(onClick = onMicClick),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isListening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                                    contentDescription = if (isListening) "Stop listening" else "Start listening",
                                    tint = OverlayTealTextDark,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = onExpandToApp,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.OpenInFull,
                            contentDescription = "Expand to full Jarvis app",
                            tint = OverlayTextMuted,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun OverlayActionCard(
    card: AssistantActionCard,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = OverlayCardBg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, OverlayCardBorder),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = actionIconFor(card.iconKind),
                    contentDescription = null,
                    tint = OverlayTextMuted,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = card.title,
                            color = OverlayTextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        when (card.status) {
                            ActionCardStatus.EXECUTED -> Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Done",
                                tint = OverlayTealBright,
                                modifier = Modifier.size(15.dp)
                            )
                            ActionCardStatus.FAILED -> Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Failed",
                                tint = JarvisColors.Red,
                                modifier = Modifier.size(14.dp)
                            )
                            else -> {}
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = card.subtitle,
                        color = when (card.status) {
                            ActionCardStatus.FAILED -> JarvisColors.Red
                            ActionCardStatus.CANCELLED -> Color(0xFF6B7280)
                            else -> OverlayTextMuted
                        },
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (card.status == ActionCardStatus.PENDING_CONFIRMATION) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onConfirm,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = JarvisColors.TealDark,
                            contentColor = OverlayTealTextDark
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(100.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text(text = "Send", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = onCancel,
                        border = BorderStroke(1.dp, Color(0xFF4B5563)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = OverlayTextPrimary),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(100.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text(text = "Cancel", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactVoiceWaveform(
    amplitude: Float,
    waveTick: Float,
    modifier: Modifier = Modifier
) {
    val bars = 12
    Row(
        modifier = modifier.height(20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        for (i in 0 until bars) {
            val phase = i * 0.55f + waveTick
            val factor = (0.35f + 0.65f * ((sin(phase.toDouble()) + 1.0) / 2.0).toFloat())
            val heightDp = (4f + 16f * amplitude * factor).coerceIn(4f, 20f)
            val color = if (i < bars / 2) OverlayTealBright else JarvisColors.Indigo
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(heightDp.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color.copy(alpha = 0.85f))
            )
        }
    }
}

private fun actionIconFor(kind: ActionIconKind): ImageVector = when (kind) {
    ActionIconKind.ALARM -> Icons.Rounded.Alarm
    ActionIconKind.MESSAGE -> Icons.AutoMirrored.Rounded.Chat
    ActionIconKind.FLASHLIGHT -> Icons.Rounded.FlashlightOn
    ActionIconKind.STATUS -> Icons.Rounded.Bolt
    ActionIconKind.APP -> Icons.Rounded.Launch
    ActionIconKind.MEDIA -> Icons.Rounded.MusicNote
    ActionIconKind.CALENDAR -> Icons.Rounded.CalendarToday
    ActionIconKind.DEVICE -> Icons.Rounded.Devices
}
