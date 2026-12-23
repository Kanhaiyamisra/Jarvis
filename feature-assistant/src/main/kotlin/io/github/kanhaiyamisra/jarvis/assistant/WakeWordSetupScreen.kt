package io.github.kanhaiyamisra.jarvis.assistant

import android.Manifest
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import io.github.kanhaiyamisra.jarvis.common.theme.JarvisColors
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Wake Words & Live Voice Test screen matching `docs/mockups/03_voice_wake_test_light.jpg`.
 * Runs a real [SherpaWakeWordEngine] microphone calibration session while visible, then cleanly
 * hands off to [WakeWordService] when the user taps "Enable Assistant & Finish".
 */
@Composable
fun WakeWordSetupScreen(
    config: KwsPhraseConfig,
    onConfigChange: (KwsPhraseConfig) -> Unit,
    onBack: () -> Unit,
    onFinish: (startWakeWordService: Boolean) -> Unit,
    currentStep: Int = 1,
    totalSteps: Int = 3,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val teal = JarvisColors.TealLight
    val indigo = JarvisColors.Indigo

    val testEngine = remember { SherpaWakeWordEngine(context) }
    val engineStatus by testEngine.status.collectAsState()
    val liveAmplitude by testEngine.amplitude.collectAsState()
    var lastDetection by remember { mutableStateOf<WakeDetectionEvent?>(null) }
    var testActive by remember { mutableStateOf(false) }
    var lastAppliedConfig by remember { mutableStateOf<KwsPhraseConfig?>(null) }

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (granted) {
            testActive = true
            lastAppliedConfig = config
            scope.launch { testEngine.start(config) }
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Hand off regardless so wake-word service works with or without notification banner
        scope.launch {
            testEngine.stop()
            val started = WakeWordService.startFromForeground(context)
            onFinish(started)
        }
    }

    val roleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { /* User returns from Android Default Assistant picker */ }

    LaunchedEffect(testEngine) {
        testEngine.detections.collect { event ->
            lastDetection = event
            AssistantOverlayCoordinator.triggerSubtleHaptic(context)
        }
    }

    // Re-apply keywords.txt live whenever user changes phrase toggles or sensitivity
    LaunchedEffect(config, testActive, hasMicPermission) {
        if (testActive && hasMicPermission && lastAppliedConfig != config) {
            lastAppliedConfig = config
            testEngine.updateConfig(config)
        }
    }

    DisposableEffect(Unit) {
        if (hasMicPermission) {
            testActive = true
            lastAppliedConfig = config
            scope.launch { testEngine.start(config) }
        }
        onDispose {
            testEngine.release()
        }
    }

    val thresholds = remember(config.sensitivity) {
        KwsConfigBuilder.computeThresholds(config.sensitivity)
    }

    val infiniteTransition = rememberInfiniteTransition(label = "wake_ring")
    val idleWave by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "idle_wave"
    )

    Scaffold(
        containerColor = colors.background,
        modifier = modifier.fillMaxSize()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            // Top header bar with back button + step dots 1/3, 2/3, 3/3
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = colors.onBackground
                    )
                }
                Text(
                    text = "Wake Words & Voice Test",
                    color = colors.onBackground,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                StepDotsRow(currentStep = currentStep, totalSteps = totalSteps, activeColor = teal)
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Animated concentric glowing teal -> indigo microphone calibration ring
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp),
                contentAlignment = Alignment.Center
            ) {
                WakeCalibrationRingCanvas(
                    amplitude = if (engineStatus is WakeEngineStatus.Listening) liveAmplitude else 0.06f,
                    phase = idleWave,
                    teal = teal,
                    indigo = indigo,
                    modifier = Modifier.fillMaxSize()
                )
                Surface(
                    shape = CircleShape,
                    color = colors.surface,
                    modifier = Modifier
                        .size(82.dp)
                        .shadow(elevation = 10.dp, shape = CircleShape, spotColor = teal.copy(alpha = 0.25f))
                        .clickable {
                            if (!hasMicPermission) {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else if (testActive) {
                                testActive = false
                                scope.launch { testEngine.stop() }
                            } else {
                                testActive = true
                                scope.launch { testEngine.start(config) }
                            }
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = "Toggle live microphone test",
                            tint = teal,
                            modifier = Modifier.size(38.dp)
                        )
                    }
                }
            }

            Text(
                text = when {
                    !hasMicPermission -> "Tap the mic to grant permission & test…"
                    !config.hasAnyPhraseEnabled -> "Enable at least one wake phrase below"
                    engineStatus is WakeEngineStatus.Listening -> "Say \"${config.primaryPromptPhrase}\" to test…"
                    engineStatus is WakeEngineStatus.PreparingAssets -> "Preparing offline KWS model…"
                    else -> "Tap the mic to test \"${config.primaryPromptPhrase}\""
                },
                color = colors.onBackground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Live detection status pill ("Detected ✓ 94%" or honest engine state)
            DetectionStatusBadge(
                lastDetection = lastDetection,
                status = engineStatus,
                hasPermission = hasMicPermission
            )

            Spacer(modifier = Modifier.height(22.dp))

            // Wake Words section
            Text(
                text = "Wake Words",
                color = colors.onSurfaceVariant,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
            )

            WakePhraseCard(
                title = "\"Hey Jarvis\"",
                subtitle = "Primary wake phrase",
                checked = config.heyJarvis,
                onCheckedChange = { onConfigChange(config.copy(heyJarvis = it)) },
                teal = teal
            )
            Spacer(modifier = Modifier.height(10.dp))

            WakePhraseCard(
                title = "\"Okay Jarvis\"",
                subtitle = null,
                checked = config.okayJarvis,
                onCheckedChange = { onConfigChange(config.copy(okayJarvis = it)) },
                teal = teal
            )
            Spacer(modifier = Modifier.height(10.dp))

            WakePhraseCard(
                title = "\"Jarvis\"",
                subtitle = "Higher false-trigger risk",
                isWarningSubtitle = true,
                checked = config.jarvis,
                onCheckedChange = { onConfigChange(config.copy(jarvis = it)) },
                teal = teal
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Sensitivity slider card
            Surface(
                color = colors.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, colors.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Sensitivity",
                            color = colors.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "${KwsConfigBuilder.sensitivityTierLabel(config.sensitivity)} · th=${
                                String.format(Locale.US, "%.2f", thresholds.baseThreshold)
                            }",
                            color = teal,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Slider(
                        value = config.sensitivity,
                        onValueChange = { onConfigChange(config.copy(sensitivity = it)) },
                        valueRange = KwsConfigBuilder.MIN_SENSITIVITY..KwsConfigBuilder.MAX_SENSITIVITY,
                        colors = SliderDefaults.colors(
                            thumbColor = teal,
                            activeTrackColor = teal,
                            inactiveTrackColor = colors.outlineVariant
                        )
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Strict", fontSize = 12.sp, color = colors.onSurfaceVariant)
                        Text("Balanced", fontSize = 12.sp, color = colors.onSurfaceVariant)
                        Text("Sensitive", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Second-pass verification toggle
            WakePhraseCard(
                title = "Second-pass verification",
                subtitle = "Rechecks wake snippet before opening overlay",
                checked = config.secondPassVerify,
                onCheckedChange = { onConfigChange(config.copy(secondPassVerify = it)) },
                teal = teal
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Zero background LLM RAM badge
            Surface(
                color = teal.copy(alpha = 0.11f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = teal,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Zero background LLM RAM — loads only when heard",
                        color = if (colors.background.red < 0.2f) JarvisColors.TealDark else Color(0xFF0F4C46),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // System integration rows: Default Assistant Role + HyperOS Autostart & Battery
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SystemActionChipCard(
                    icon = Icons.Rounded.RecordVoiceOver,
                    title = "Default Assistant",
                    subtitle = "Set ROLE_ASSISTANT",
                    teal = teal,
                    onClick = {
                        launchDefaultAssistantPicker(context) { intent ->
                            runCatching { roleLauncher.launch(intent) }
                                .onFailure { runCatching { context.startActivity(intent) } }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
                SystemActionChipCard(
                    icon = Icons.Rounded.BatteryChargingFull,
                    title = "HyperOS Autostart",
                    subtitle = "Battery: No restrictions",
                    teal = teal,
                    onClick = { openHyperOsAutostartAndBattery(context) },
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Primary CTA
            Button(
                onClick = {
                    val finishAction = {
                        scope.launch {
                            testEngine.stop()
                            val started = if (hasMicPermission && config.hasAnyPhraseEnabled) {
                                WakeWordService.startFromForeground(context)
                            } else {
                                false
                            }
                            onFinish(started)
                        }
                    }
                    if (!hasMicPermission) {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        finishAction()
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = teal,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(27.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
            ) {
                Text(
                    text = "Enable Assistant & Finish",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun StepDotsRow(currentStep: Int, totalSteps: Int, activeColor: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (step in 1..totalSteps) {
            val isActive = step == currentStep
            Surface(
                color = if (isActive) activeColor else Color.Transparent,
                shape = RoundedCornerShape(100.dp)
            ) {
                Text(
                    text = "$step/$totalSteps",
                    color = if (isActive) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = if (isActive) 10.dp else 4.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun WakeCalibrationRingCanvas(
    amplitude: Float,
    phase: Float,
    teal: Color,
    indigo: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val baseRadius = 46.dp.toPx()
        val ampBoost = amplitude.coerceIn(0f, 1f) * 16.dp.toPx()

        // 5 concentric teal -> indigo calibration rings
        for (ring in 1..5) {
            val radius = baseRadius + ring * 13.dp.toPx() + ampBoost * (ring / 5f)
            val strokePx = if (ring == 2) 3.dp.toPx() else 2.dp.toPx()
            val alpha = (0.48f - ring * 0.08f).coerceAtLeast(0.08f) + amplitude * 0.14f
            drawCircle(
                brush = Brush.horizontalGradient(
                    colors = listOf(teal.copy(alpha = alpha), indigo.copy(alpha = alpha)),
                    startX = center.x - radius,
                    endX = center.x + radius
                ),
                radius = radius,
                center = center,
                style = Stroke(width = strokePx)
            )
        }

        // Flanking symmetric equalizer bars (left teal, right indigo)
        val barCount = 8
        val barSpacing = 9.dp.toPx()
        val barWidth = 3.5.dp.toPx()
        val startOffset = baseRadius + 26.dp.toPx()

        for (i in 0 until barCount) {
            val env = 1f - (i / barCount.toFloat())
            val wave = ((sin((phase + i * 0.7f).toDouble()) + 1.0) / 2.0).toFloat()
            val barHeight = (10.dp.toPx() + (38.dp.toPx() * (0.2f + amplitude * 0.8f) * env * (0.45f + 0.55f * wave)))
            val barAlpha = (0.18f + env * 0.55f).coerceIn(0f, 0.8f)

            val leftX = center.x - startOffset - i * barSpacing
            drawRoundRect(
                color = teal.copy(alpha = barAlpha),
                topLeft = Offset(leftX - barWidth / 2f, center.y - barHeight / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )

            val rightX = center.x + startOffset + i * barSpacing
            drawRoundRect(
                color = indigo.copy(alpha = barAlpha),
                topLeft = Offset(rightX - barWidth / 2f, center.y - barHeight / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

@Composable
private fun DetectionStatusBadge(
    lastDetection: WakeDetectionEvent?,
    status: WakeEngineStatus,
    hasPermission: Boolean
) {
    val bg: Color
    val fg: Color
    val text: String
    val showCheck: Boolean

    when {
        lastDetection != null -> {
            val pct = (lastDetection.confidenceEstimate * 100f).roundToInt().coerceIn(50, 99)
            bg = Color(0xFFDCFCE7)
            fg = Color(0xFF15803D)
            text = "Detected · \"${lastDetection.phrase}\" · $pct%"
            showCheck = true
        }
        !hasPermission || status is WakeEngineStatus.PausedPermissionMissing -> {
            bg = JarvisColors.Amber.copy(alpha = 0.16f)
            fg = Color(0xFFB45309)
            text = "Microphone permission needed"
            showCheck = false
        }
        status is WakeEngineStatus.PausedNativeUnavailable -> {
            bg = JarvisColors.Amber.copy(alpha = 0.16f)
            fg = Color(0xFFB45309)
            text = "KWS native library unavailable on this ABI"
            showCheck = false
        }
        status is WakeEngineStatus.Error -> {
            bg = JarvisColors.Red.copy(alpha = 0.14f)
            fg = JarvisColors.Red
            text = status.message.take(48)
            showCheck = false
        }
        status is WakeEngineStatus.Listening -> {
            bg = JarvisColors.TealLight.copy(alpha = 0.14f)
            fg = JarvisColors.TealLight
            text = "Live mic active · 0 MB LLM RAM"
            showCheck = false
        }
        else -> {
            bg = MaterialTheme.colorScheme.surfaceVariant
            fg = MaterialTheme.colorScheme.onSurfaceVariant
            text = "Mic test idle"
            showCheck = false
        }
    }

    Surface(color = bg, shape = RoundedCornerShape(100.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (showCheck) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = text,
                color = fg,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun WakePhraseCard(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    teal: Color,
    isWarningSubtitle: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = colors.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (isWarningSubtitle) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = Color(0xFFB45309),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Text(
                            text = subtitle,
                            color = if (isWarningSubtitle) Color(0xFFB45309) else colors.onSurfaceVariant,
                            fontSize = 12.sp
                        )
                    }
                }
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = teal,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = colors.outline
                )
            )
        }
    }
}

@Composable
private fun SystemActionChipCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    teal: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = teal,
                modifier = Modifier.size(20.dp)
            )
            Column {
                Text(
                    text = title,
                    color = colors.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    text = subtitle,
                    color = colors.onSurfaceVariant,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
        }
    }
}

fun launchDefaultAssistantPicker(context: Context, launchIntent: (Intent) -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val roleManager = context.getSystemService(RoleManager::class.java)
        if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_ASSISTANT) &&
            !roleManager.isRoleHeld(RoleManager.ROLE_ASSISTANT)
        ) {
            launchIntent(roleManager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
            return
        }
    }
    val fallback = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    launchIntent(fallback)
}

/**
 * 1-tap deep-link helper for Xiaomi/Poco HyperOS Autostart and Battery Saver (No Restrictions),
 * falling back cleanly to standard Android battery optimization and app details settings.
 */
fun openHyperOsAutostartAndBattery(context: Context) {
    val candidates = listOf(
        Intent().setComponent(
            ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity"
            )
        ),
        Intent().setComponent(
            ComponentName(
                "com.miui.powerkeeper",
                "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
            )
        ).apply {
            putExtra("package_name", context.packageName)
            putExtra("package_label", "Jarvis")
        },
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        },
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
    )

    for (intent in candidates) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(context.packageManager) != null) {
            val ok = runCatching { context.startActivity(intent) }.isSuccess
            if (ok) return
        }
    }
    // Final direct attempt in case package visibility filtered resolveActivity
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }
}
