package io.github.kanhaiyamisra.jarvis.settings

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kanhaiyamisra.jarvis.common.data.PreferencesRepository
import io.github.kanhaiyamisra.jarvis.common.data.SecureApiKeyStore
import io.github.kanhaiyamisra.jarvis.common.model.CloudProviderType
import io.github.kanhaiyamisra.jarvis.common.model.CuratedCatalog
import io.github.kanhaiyamisra.jarvis.common.model.ImageMaxResolution
import io.github.kanhaiyamisra.jarvis.common.model.InstalledModel
import io.github.kanhaiyamisra.jarvis.common.model.JarvisPreferences
import io.github.kanhaiyamisra.jarvis.common.model.Qwen4bVariant
import io.github.kanhaiyamisra.jarvis.common.theme.JarvisColors
import io.github.kanhaiyamisra.jarvis.common.theme.ThemeMode
import io.github.kanhaiyamisra.jarvis.engine.BenchmarkResult
import io.github.kanhaiyamisra.jarvis.engine.DiskKvCacheManager
import io.github.kanhaiyamisra.jarvis.engine.EngineState
import io.github.kanhaiyamisra.jarvis.engine.LlamaServerArgsBuilder
import io.github.kanhaiyamisra.jarvis.hardware.BackendMode
import io.github.kanhaiyamisra.jarvis.hardware.ContextBudgetCalculator
import io.github.kanhaiyamisra.jarvis.hardware.CpuTopology
import io.github.kanhaiyamisra.jarvis.hardware.GgufModelMetadata
import io.github.kanhaiyamisra.jarvis.hardware.KvCacheQuant
import io.github.kanhaiyamisra.jarvis.hardware.MemoryTelemetry
import io.github.kanhaiyamisra.jarvis.hardware.RuntimeProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Full Jarvis Settings screen matching `docs/mockups/07_settings_jarvis_dark.jpg`
 * with native Material 3 Light/Dark theming.
 *
 * Includes:
 * - Appearance (`System | Light | Dark`)
 * - Assistant & Voice (`Set as Default Assistant`, Wake Words, Tier 2 A11y opt-in, Voice packs)
 * - Engine & UNLIMITED Context (`Auto Safe` + ANY positive integer, zero upper cap, amber/red warnings)
 * - Honest live `/proc/meminfo` RAM meter (ZERO fake RAM Booster buttons!)
 * - On-Device SM4450 Auto-Tuner & 1-tap Speed Benchmark
 * - Quantized Disk KV Cache manager (`kv_v<tag>`)
 * - Image & Vision preprocessing settings + 3-mode Qwen3.5-4B selector + token cost preview
 * - Web Search & Offline-Only (Airgap) toggles + Custom SearXNG URL
 * - Optional Cloud API Providers backed by Keystore-encrypted [SecureApiKeyStore]
 * - About & Third-Party Runtime Credits
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    preferences: JarvisPreferences,
    preferencesRepository: PreferencesRepository,
    modifier: Modifier = Modifier,
    installedModels: List<InstalledModel> = emptyList(),
    installedVoicePacks: Set<String> = emptySet(),
    engineState: EngineState = EngineState.Idle,
    onRunAutoTune: (suspend (onProgress: (String) -> Unit) -> Result<String>)? = null,
    onRunBenchmark: (suspend () -> Result<BenchmarkResult>)? = null,
    onBackClick: () -> Unit = {},
    onOpenWakeWordsClick: () -> Unit = {},
    onOpenModelStoreClick: () -> Unit = {},
    onSetDefaultAssistantClick: (() -> Unit)? = null,
    onOpenAccessibilitySettingsClick: (() -> Unit)? = null,
    hasAccessibilityService: Boolean = true
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val topology = remember { CpuTopology.detect() }
    val keyStore = remember { SecureApiKeyStore(context) }
    val diskKvManager = remember {
        DiskKvCacheManager(
            cacheRootDir = File(context.cacheDir, "kv_cache"),
            engineVersionTag = LlamaServerArgsBuilder.PINNED_ENGINE_TAG
        )
    }

    // Live /proc/meminfo telemetry (refreshes every 2 seconds)
    var memorySnapshot by remember { mutableStateOf(MemoryTelemetry.snapshot(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            memorySnapshot = MemoryTelemetry.snapshot(context)
            delay(2000L)
        }
    }

    // Disk KV cache usage
    var diskKvBytes by remember { mutableLongStateOf(0L) }
    var lastClearedMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        diskKvBytes = withContext(Dispatchers.IO) { diskKvManager.activeUsageBytes() }
    }

    // Active coding model metadata for live Safe Max & KV calculations
    val activeCodingModel = remember(installedModels, preferences.activeCodingModelId) {
        installedModels.firstOrNull { it.id == preferences.activeCodingModelId }
            ?: installedModels.firstOrNull()
    }
    val effectiveMetadata = remember(activeCodingModel, preferences.qwen4bVariant) {
        if (activeCodingModel != null && activeCodingModel.blockCount > 0) {
            GgufModelMetadata(
                version = 3,
                tensorCount = 0L,
                kvCount = 0L,
                architecture = activeCodingModel.architecture,
                modelName = activeCodingModel.displayName,
                blockCount = activeCodingModel.blockCount,
                fullAttentionLayers = activeCodingModel.fullAttentionLayers.coerceAtLeast(1),
                slidingWindowLayers = 0,
                recurrentOrConvLayers = (activeCodingModel.blockCount - activeCodingModel.fullAttentionLayers).coerceAtLeast(0),
                contextLength = activeCodingModel.contextLength.coerceAtLeast(1024),
                embeddingLength = 0,
                attentionHeadCount = activeCodingModel.kvHeadCount.coerceAtLeast(1),
                kvHeadCountPerFullLayer = activeCodingModel.kvHeadCount.coerceAtLeast(1),
                keyLength = activeCodingModel.keyLength.coerceAtLeast(32),
                valueLength = activeCodingModel.valueLength.coerceAtLeast(32),
                slidingWindow = 0,
                loopCount = activeCodingModel.loopCount.coerceAtLeast(1),
                nextnPredictLayers = if (activeCodingModel.supportsMtp && preferences.qwen4bVariant == Qwen4bVariant.MTP_SPEED) 1 else 0,
                weightFileBytes = activeCodingModel.fileSizeBytes
            )
        } else {
            // Honest reference estimate (Qwen3.5-4B Q4_K_M) when no local model is selected yet
            GgufModelMetadata(
                version = 3,
                tensorCount = 0L,
                kvCount = 0L,
                architecture = "qwen35",
                modelName = "Qwen3.5-4B (reference)",
                blockCount = 32,
                fullAttentionLayers = 8,
                slidingWindowLayers = 0,
                recurrentOrConvLayers = 24,
                contextLength = 32768,
                embeddingLength = 2560,
                attentionHeadCount = 16,
                kvHeadCountPerFullLayer = 4,
                keyLength = 256,
                valueLength = 256,
                slidingWindow = 0,
                loopCount = 1,
                nextnPredictLayers = 1,
                weightFileBytes = 2830L * 1024L * 1024L
            )
        }
    }
    val activeMmprojBytes = remember(activeCodingModel, preferences.visionEnabled, preferences.qwen4bVariant, preferences.visionDisabledModelIds) {
        when {
            !preferences.visionEnabled -> 0L
            activeCodingModel != null && activeCodingModel.id in preferences.visionDisabledModelIds -> 0L
            activeCodingModel?.id == "qwen3.5-4b" && preferences.qwen4bVariant != Qwen4bVariant.VISION -> 0L
            else -> activeCodingModel?.mmprojSizeBytes ?: 0L
        }
    }
    val budgetResult = remember(effectiveMetadata, memorySnapshot.availableBytes, preferences.kvQuant, activeMmprojBytes) {
        ContextBudgetCalculator.calculate(
            metadata = effectiveMetadata,
            availableRamBytes = memorySnapshot.availableBytes,
            selectedKvQuant = preferences.kvQuant,
            profile = RuntimeProfile.WORKSPACE_WITH_PI,
            mmprojFileBytes = activeMmprojBytes,
            maxUiCap = 32768
        )
    }

    // Auto-Tuner & Speed Benchmark live state
    var isTuningOrBench by remember { mutableStateOf(false) }
    var benchStatusMsg by remember { mutableStateOf<String?>(null) }

    // Unlimited numeric context window state (NO upper cap, NO clamping!)
    var contextInputText by remember(preferences.customContextTokens) {
        mutableStateOf(preferences.customContextTokens?.toString().orEmpty())
    }
    val contextParse = remember(contextInputText) {
        SettingsLogic.parseUnlimitedContextInput(contextInputText)
    }
    val effectiveContextTokens = remember(contextParse, budgetResult.safeRecommendedContext) {
        when {
            contextParse.isValid && !contextParse.isAutoSafe && contextParse.tokens != null -> contextParse.tokens
            budgetResult.safeRecommendedContext > 0 -> budgetResult.safeRecommendedContext
            else -> 4096
        }
    }
    val estimatedKvBytes = remember(budgetResult, effectiveContextTokens, preferences.kvQuant) {
        budgetResult.estimateKvBytes(effectiveContextTokens, preferences.kvQuant)
    }
    val contextAssessment = remember(effectiveContextTokens, budgetResult, estimatedKvBytes) {
        SettingsLogic.assessContextRisk(
            requestedTokens = effectiveContextTokens,
            safeRecommended = budgetResult.safeRecommendedContext,
            hardCrashCeiling = budgetResult.hardCrashCeiling,
            estimatedKvBytes = estimatedKvBytes
        )
    }

    // Web Search custom SearXNG URL state
    var searxngInput by remember(preferences.customSearxngUrl) { mutableStateOf(preferences.customSearxngUrl) }

    // Cloud API Provider Keystore state
    val selectedProvider = preferences.activeCloudProvider
    var cloudKeyInput by remember(selectedProvider) { mutableStateOf(keyStore.getKey(selectedProvider)) }
    var cloudKeyVisible by remember(selectedProvider) { mutableStateOf(false) }
    var cloudKeySavedFlag by remember(selectedProvider) { mutableStateOf(keyStore.hasKey(selectedProvider)) }
    var cloudKeyStatusMsg by remember(selectedProvider) { mutableStateOf<String?>(null) }
    var cloudModelInput by remember(selectedProvider, preferences.cloudModelId) {
        mutableStateOf(preferences.cloudModelId.ifBlank { selectedProvider.defaultModel })
    }
    var cloudBaseUrlInput by remember(selectedProvider, preferences.cloudCustomBaseUrl) {
        mutableStateOf(preferences.cloudCustomBaseUrl.ifBlank { selectedProvider.defaultBaseUrl })
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
            .imePadding()
    ) {
        // Top app bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBackClick) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 10.dp)
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. APPEARANCE
            SettingsCard {
                Text(
                    text = "Appearance",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(10.dp))
                val currentTheme = remember(preferences.themeMode) {
                    ThemeMode.entries.firstOrNull { it.name == preferences.themeMode } ?: ThemeMode.SYSTEM
                }
                SegmentedOptionRow(
                    options = ThemeMode.entries.map { it.label },
                    selectedIndex = ThemeMode.entries.indexOf(currentTheme),
                    onSelect = { index ->
                        val chosen = ThemeMode.entries[index]
                        scope.launch { preferencesRepository.update { it.themeMode(chosen.name) } }
                    }
                )
            }

            // 2. ASSISTANT & VOICE
            SettingsCard(title = "Assistant & Voice") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Set as Default Assistant",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Launch Jarvis from power button or corner swipe",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable {
                                if (onSetDefaultAssistantClick != null) {
                                    onSetDefaultAssistantClick()
                                } else {
                                    launchSettingsSafely(context, Settings.ACTION_VOICE_INPUT_SETTINGS)
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Configure",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                SettingsDivider()

                SettingsNavRow(
                    icon = Icons.Rounded.Mic,
                    title = "\"Hey Jarvis\" Wake Words & Voice Test",
                    subtitle = buildString {
                        val activePhrases = mutableListOf<String>()
                        if (preferences.wakeHeyJarvis) activePhrases += "Hey Jarvis"
                        if (preferences.wakeOkayJarvis) activePhrases += "Okay Jarvis"
                        if (preferences.wakeJarvis) activePhrases += "Jarvis"
                        append(if (activePhrases.isEmpty()) "All wake words off" else activePhrases.joinToString(" · "))
                    },
                    onClick = onOpenWakeWordsClick
                )

                SettingsDivider()

                // Hands-Free Accessibility Mode (Opt-in Tier 2 in handsfree edition; omitted in standard for Play Protect)
                if (hasAccessibilityService) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AccessibilityNew,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Hands-Free Accessibility Mode",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Opt-in Tier 2 · Experimental Quick Settings tile for screen actions",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = preferences.tier2AccessibilityEnabled,
                            onCheckedChange = { enabled ->
                                scope.launch { preferencesRepository.update { it.tier2AccessibilityEnabled(enabled) } }
                            },
                            colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary)
                        )
                    }
                    TextButton(
                        onClick = {
                            if (onOpenAccessibilitySettingsClick != null) {
                                onOpenAccessibilitySettingsClick()
                            } else {
                                launchSettingsSafely(context, Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                    ) {
                        Text(
                            text = "Open Android Accessibility Settings",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AccessibilityNew,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Hands-Free Automation (Optional Edition)",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Standard edition omits Accessibility permission so Google Play Protect installs cleanly. All Tier 1 app/phone controls remain enabled.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    TextButton(
                        onClick = {
                            runCatching {
                                val intent = Intent(
                                    Intent.ACTION_VIEW,
                                    android.net.Uri.parse("https://github.com/Kanhaiyamisra/Jarvis/releases")
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                    ) {
                        Text(
                            text = "View Hands-Free APK on GitHub Releases",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                SettingsDivider()

                // Voice Engine selectors (Built-in Offline + installed Sherpa-ONNX packs)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.RecordVoiceOver,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Voice: ${if (preferences.voiceSttEngine == "builtin" && preferences.voiceTtsEngine == "builtin") "Built-in Offline" else "Custom Sherpa Pack"}",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Optional Whisper STT / Piper / Kokoro TTS packs",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onOpenModelStoreClick) {
                        Text("Packs")
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "STT Engine",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CompactSelectChip(
                        label = "Built-in Offline",
                        selected = preferences.voiceSttEngine == "builtin",
                        onClick = { scope.launch { preferencesRepository.update { it.voiceSttEngine("builtin") } } }
                    )
                    CuratedCatalog.VOICE_PACKS.filter { it.type == "STT" && it.id in installedVoicePacks }.forEach { pack ->
                        CompactSelectChip(
                            label = pack.engine.replaceFirstChar { it.uppercase() },
                            selected = preferences.voiceSttEngine == pack.id,
                            onClick = { scope.launch { preferencesRepository.update { it.voiceSttEngine(pack.id) } } }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "TTS Engine",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CompactSelectChip(
                        label = "Built-in Offline",
                        selected = preferences.voiceTtsEngine == "builtin",
                        onClick = { scope.launch { preferencesRepository.update { it.voiceTtsEngine("builtin") } } }
                    )
                    CuratedCatalog.VOICE_PACKS.filter { it.type == "TTS" && it.id in installedVoicePacks }.forEach { pack ->
                        CompactSelectChip(
                            label = pack.engine.replaceFirstChar { it.uppercase() },
                            selected = preferences.voiceTtsEngine == pack.id,
                            onClick = { scope.launch { preferencesRepository.update { it.voiceTtsEngine(pack.id) } } }
                        )
                    }
                }
            }

            // 3. ENGINE & UNLIMITED CONTEXT
            SettingsCard(title = "Engine & Context") {
                // Compute Backend selector
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Backend",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(0.35f)
                    )
                    SegmentedOptionRow(
                        options = listOf("Auto (CPU)", "CPU", "GPU"),
                        selectedIndex = when (preferences.backendMode) {
                            BackendMode.AUTO_CPU -> 0
                            BackendMode.CPU -> 1
                            BackendMode.GPU -> 2
                        },
                        onSelect = { index ->
                            val chosen = when (index) {
                                0 -> BackendMode.AUTO_CPU
                                1 -> BackendMode.CPU
                                else -> BackendMode.GPU
                            }
                            scope.launch { preferencesRepository.update { it.backendMode(chosen) } }
                        },
                        modifier = Modifier.weight(0.65f)
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${topology.socModel} · ${topology.gpuNote}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Honest Live RAM Meter (/proc/meminfo — NO fake RAM Booster!)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Live RAM · ${"%.1f".format(Locale.US, memorySnapshot.usedMiB / 1024.0)} / ${"%.1f".format(Locale.US, memorySnapshot.totalMiB / 1024.0)} GB used",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${memorySnapshot.availableMiB} MiB free",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (memorySnapshot.isLowMemory) JarvisColors.Red else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { memorySnapshot.usedFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(50)),
                    color = when {
                        memorySnapshot.usedFraction > 0.88f -> JarvisColors.Red
                        memorySnapshot.usedFraction > 0.72f -> JarvisColors.Amber
                        else -> MaterialTheme.colorScheme.primary
                    },
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
                Text(
                    text = "Direct /proc/meminfo telemetry · mmap enabled, mlock disabled for OS safety",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )

                SettingsDivider()

                // UNLIMITED NUMERIC CONTEXT WINDOW INPUT BOX (ZERO upper cap, ZERO clamping!)
                Text(
                    text = "Context Length · ${activeCodingModel?.displayName ?: "Qwen3.5-4B (reference)"}",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Recommended Safe Max: ${if (budgetResult.safeRecommendedContext > 0) SettingsLogic.formatTokenCount(budgetResult.safeRecommendedContext) else "Insufficient RAM"} · Hard ceiling: ${if (budgetResult.hardCrashCeiling > 0) SettingsLogic.formatTokenCount(budgetResult.hardCrashCeiling) else "N/A"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = JarvisColors.Emerald
                )
                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = contextInputText,
                    onValueChange = { raw ->
                        contextInputText = raw
                        val parsed = SettingsLogic.parseUnlimitedContextInput(raw)
                        if (parsed.isValid) {
                            scope.launch {
                                preferencesRepository.update { it.customContextTokens(parsed.tokens) }
                            }
                        }
                    },
                    label = { Text("Context window tokens (no upper limit)") },
                    placeholder = {
                        Text(
                            if (budgetResult.safeRecommendedContext > 0) {
                                "Auto Safe (${budgetResult.safeRecommendedContext})"
                            } else {
                                "Auto Safe (e.g., 4096, 32768, 131072)"
                            }
                        )
                    },
                    singleLine = true,
                    isError = !contextParse.isValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = {
                        val infoText = if (!contextParse.isValid) {
                            contextParse.errorMessage.orEmpty()
                        } else {
                            val modeTag = if (contextParse.isAutoSafe) "Auto Safe" else "Custom"
                            "$modeTag: ${SettingsLogic.formatTokenCount(effectiveContextTokens)} tokens · Est. KV (${preferences.kvQuant.llamaFlag}): ~${SettingsLogic.formatBytes(estimatedKvBytes)}"
                        }
                        Text(infoText)
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = when (contextAssessment.warningLevel) {
                            ContextWarningLevel.RED_OOM_RISK -> JarvisColors.Red
                            ContextWarningLevel.AMBER_TIGHT -> JarvisColors.Amber
                            ContextWarningLevel.NONE -> MaterialTheme.colorScheme.primary
                        },
                        unfocusedBorderColor = when (contextAssessment.warningLevel) {
                            ContextWarningLevel.RED_OOM_RISK -> JarvisColors.Red.copy(alpha = 0.7f)
                            ContextWarningLevel.AMBER_TIGHT -> JarvisColors.Amber.copy(alpha = 0.7f)
                            ContextWarningLevel.NONE -> MaterialTheme.colorScheme.outline
                        }
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(6.dp))

                // Preset chips: Auto Safe, 8k, 16k, 32k, 64k, 128k
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SettingsLogic.CONTEXT_PRESETS.forEach { (label, value) ->
                        val isSelected = if (value == null) {
                            preferences.customContextTokens == null && contextInputText.isBlank()
                        } else {
                            preferences.customContextTokens == value
                        }
                        CompactSelectChip(
                            label = label,
                            selected = isSelected,
                            onClick = {
                                contextInputText = value?.toString().orEmpty()
                                scope.launch {
                                    preferencesRepository.update { it.customContextTokens(value) }
                                }
                            }
                        )
                    }
                }

                // Clear Amber/Red OOM Risk Warning Banner (never blocks or rejects valid positive numbers!)
                val warningMsg = contextAssessment.warningMessage
                if (contextParse.isValid && contextAssessment.warningLevel != ContextWarningLevel.NONE && warningMsg != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    val isRed = contextAssessment.warningLevel == ContextWarningLevel.RED_OOM_RISK
                    val bannerColor = if (isRed) JarvisColors.Red else JarvisColors.Amber
                    val textColor = if (isRed) MaterialTheme.colorScheme.error else Color(0xFFD97706)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = bannerColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, bannerColor.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (isRed) Icons.Rounded.ErrorOutline else Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier
                                    .size(18.dp)
                                    .padding(top = 1.dp)
                            )
                            Text(
                                text = warningMsg,
                                style = MaterialTheme.typography.bodySmall,
                                color = textColor,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                SettingsDivider()

                // KV Quant selector (q4_0 | q8_0)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "KV Cache Quant",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(0.45f)
                    )
                    SegmentedOptionRow(
                        options = listOf("q4_0", "q8_0"),
                        selectedIndex = if (preferences.kvQuant == KvCacheQuant.Q8_0) 1 else 0,
                        onSelect = { idx ->
                            val quant = if (idx == 1) KvCacheQuant.Q8_0 else KvCacheQuant.Q4_0
                            scope.launch { preferencesRepository.update { it.kvQuant(quant) } }
                        },
                        modifier = Modifier.weight(0.55f)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Quantized Disk KV Cache (2 GiB) toggle + live usage + Clear button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Storage,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Quantized Disk KV Cache",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "2 GiB cap · ${preferences.kvQuant.llamaFlag} · Used: ${SettingsLogic.formatBytes(diskKvBytes)} (kv_v${LlamaServerArgsBuilder.PINNED_ENGINE_TAG})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = preferences.diskKvEnabled,
                        onCheckedChange = { enabled ->
                            scope.launch { preferencesRepository.update { it.diskKvEnabled(enabled) } }
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary)
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    lastClearedMessage?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelSmall,
                            color = JarvisColors.Emerald
                        )
                    } ?: Spacer(modifier = Modifier.width(1.dp))

                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val reclaimed = withContext(Dispatchers.IO) { diskKvManager.clearAll() }
                                diskKvBytes = withContext(Dispatchers.IO) { diskKvManager.activeUsageBytes() }
                                lastClearedMessage = "Cleared ${SettingsLogic.formatBytes(reclaimed)}"
                            }
                        },
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Clear Disk KV Cache", style = MaterialTheme.typography.labelMedium)
                    }
                }

                SettingsDivider()

                // On-Device SM4450 Auto-Tuner & 1-tap Speed Benchmark
                Text(
                    text = "SM4450 Thread Auto-Tuner & Benchmark",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                val tunedLabel = if (preferences.tunedDecodeThreads > 0) {
                    "Saved profile: t=${preferences.tunedDecodeThreads}, tb=${preferences.tunedBatchThreads}, ub=${preferences.tunedUbatchSize}"
                } else {
                    "Default SM4450 profile: 2×A78 + 2×A55 decode (t=4, tb=6, ub=256)"
                }
                Text(
                    text = tunedLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (preferences.lastBenchSummary.isNotBlank() || benchStatusMsg != null) {
                    Text(
                        text = benchStatusMsg ?: preferences.lastBenchSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        enabled = !isTuningOrBench && onRunAutoTune != null,
                        onClick = {
                            val fn = onRunAutoTune ?: return@Button
                            isTuningOrBench = true
                            benchStatusMsg = "Running 3s on-device thread sweep…"
                            scope.launch {
                                val res = fn { msg -> benchStatusMsg = msg }
                                benchStatusMsg = res.fold(
                                    onSuccess = { it },
                                    onFailure = { "Auto-tune failed: ${it.message}" }
                                )
                                isTuningOrBench = false
                            }
                        },
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (isTuningOrBench) "Tuning…" else "Optimize for My Phone", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        enabled = !isTuningOrBench && onRunBenchmark != null && engineState is EngineState.Ready,
                        onClick = {
                            val fn = onRunBenchmark ?: return@OutlinedButton
                            isTuningOrBench = true
                            benchStatusMsg = "Benchmarking active model…"
                            scope.launch {
                                val res = fn()
                                benchStatusMsg = res.fold(
                                    onSuccess = { it.toCompactSummary() },
                                    onFailure = { "Benchmark failed: ${it.message}" }
                                )
                                isTuningOrBench = false
                            }
                        },
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text("Run Speed Benchmark", style = MaterialTheme.typography.labelMedium)
                    }
                }

                SettingsDivider()

                // Official Pi Workspace Safety Approval toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Pi Tool Approval Mode",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Ask Approve Once / Allow Session / Deny before Pi edits files or runs bash",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = preferences.piApprovalMode,
                        onCheckedChange = { enabled ->
                            scope.launch { preferencesRepository.update { it.piApprovalMode(enabled) } }
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary)
                    )
                }
            }

            // 4. IMAGE & VISION SETTINGS
            SettingsCard(title = "Image & Vision") {
                val hasMmproj = activeCodingModel?.mmprojPath != null
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoCamera,
                        contentDescription = null,
                        tint = if (hasMmproj) JarvisColors.Indigo else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Vision Processing",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (hasMmproj) {
                                "Active mmproj: ${File(activeCodingModel!!.mmprojPath!!).name} (${SettingsLogic.formatBytes(activeCodingModel.mmprojSizeBytes)})"
                            } else {
                                "No mmproj bundled on active model — install LFM3-VL-2B or Qwen3.5-4B Vision"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = preferences.visionEnabled,
                        onCheckedChange = { enabled ->
                            scope.launch { preferencesRepository.update { it.visionEnabled(enabled) } }
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary)
                    )
                }

                SettingsDivider()

                // Explicit Qwen3.5-4B 3-mode mutual-exclusion switch
                Text(
                    text = "Qwen3.5-4B Mode (Mutual Exclusion)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Choose one: Text-Only saves ~500 MB RAM; MTP Speed and --mmproj cannot run together (llama.cpp #30698).",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Qwen4bVariant.entries.forEach { variant ->
                        CompactSelectChip(
                            label = variant.label,
                            selected = preferences.qwen4bVariant == variant,
                            onClick = { scope.launch { preferencesRepository.update { it.qwen4bVariant(variant) } } }
                        )
                    }
                }

                SettingsDivider()

                // Max Image Resolution selector (512px | 768px | 1024px | Original)
                Text(
                    text = "Max Image Resolution",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ImageMaxResolution.entries.forEach { res ->
                        val shortLabel = if (res == ImageMaxResolution.ORIGINAL) "Original" else "${res.maxPixels}px"
                        CompactSelectChip(
                            label = shortLabel,
                            selected = preferences.imageMaxResolution == res,
                            onClick = { scope.launch { preferencesRepository.update { it.imageMaxResolution(res) } } }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // JPEG Compression Quality (60% | 75% | 85% | 95%)
                Text(
                    text = "JPEG Compression Quality",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImagePreprocessor.JPEG_QUALITY_PRESETS.forEach { quality ->
                        CompactSelectChip(
                            label = "$quality%",
                            selected = preferences.imageJpegQuality == quality,
                            onClick = { scope.launch { preferencesRepository.update { it.imageJpegQuality(quality) } } }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Estimated Vision Token Cost Preview
                val screenTokens = ImagePreprocessor.estimateVisionTokens(1280, 720, preferences.imageMaxResolution)
                val photoTokens = ImagePreprocessor.estimateVisionTokens(4000, 3000, preferences.imageMaxResolution)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = "Estimated Vision Token Cost (${preferences.imageMaxResolution.label})",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Screenshot (1280×720): ~${SettingsLogic.formatTokenCount(screenTokens)} tok · Photo (12 MP): ~${SettingsLogic.formatTokenCount(photoTokens)} tok",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // 5. WEB SEARCH & OFFLINE MODE
            SettingsCard(title = "Web Search & Offline Mode") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WifiOff,
                        contentDescription = null,
                        tint = if (preferences.offlineOnlyMode) JarvisColors.Amber else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Offline-Only (Airgap)",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Blocks Hugging Face search, web search, and cloud APIs",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = preferences.offlineOnlyMode,
                        onCheckedChange = { enabled ->
                            scope.launch { preferencesRepository.update { it.offlineOnlyMode(enabled) } }
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = JarvisColors.Amber)
                    )
                }

                SettingsDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Public,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Agent Web Search (Free Keyless)",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Searches web for real-time answers when online",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = preferences.webSearchEnabled && !preferences.offlineOnlyMode,
                        enabled = !preferences.offlineOnlyMode,
                        onCheckedChange = { enabled ->
                            scope.launch { preferencesRepository.update { it.webSearchEnabled(enabled) } }
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = searxngInput,
                    onValueChange = { url ->
                        searxngInput = url
                        scope.launch { preferencesRepository.update { it.customSearxngUrl(url.trim()) } }
                    },
                    enabled = !preferences.offlineOnlyMode,
                    label = { Text("Custom SearXNG URL (optional)") },
                    placeholder = { Text("https://searx.example.com") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // 6. CLOUD API PROVIDERS (OPTIONAL, KEYSTORE-ENCRYPTED)
            SettingsCard(title = "Cloud API Providers (Optional)") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "API keys encrypted in Android Keystore via EncryptedSharedPreferences.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CloudProviderType.entries.forEach { provider ->
                        CompactSelectChip(
                            label = provider.displayName,
                            selected = selectedProvider == provider,
                            onClick = {
                                scope.launch {
                                    preferencesRepository.update {
                                        it.activeCloudProvider(provider)
                                        it.cloudModelId(provider.defaultModel)
                                        it.cloudCustomBaseUrl(provider.defaultBaseUrl)
                                    }
                                }
                            }
                        )
                    }
                }

                if (selectedProvider == CloudProviderType.LOCAL) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = JarvisColors.Emerald.copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = JarvisColors.Emerald, modifier = Modifier.size(18.dp))
                            Text(
                                text = "Using 100% local GGUF engine on 127.0.0.1:18080 — zero API keys needed.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                } else {
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = cloudKeyInput,
                        onValueChange = {
                            cloudKeyInput = it
                            cloudKeyStatusMsg = null
                        },
                        label = { Text("${selectedProvider.displayName} API Key") },
                        placeholder = {
                            Text(if (cloudKeySavedFlag) SettingsLogic.maskApiKey(keyStore.getKey(selectedProvider)) else "Paste API key")
                        },
                        leadingIcon = { Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            IconButton(onClick = { cloudKeyVisible = !cloudKeyVisible }) {
                                Icon(
                                    imageVector = if (cloudKeyVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (cloudKeyVisible) "Hide key" else "Show key"
                                )
                            }
                        },
                        visualTransformation = if (cloudKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = cloudModelInput,
                        onValueChange = { cloudModelInput = it },
                        label = { Text("Model ID") },
                        placeholder = { Text(selectedProvider.defaultModel.ifBlank { "e.g., gpt-4o-mini" }) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = cloudBaseUrlInput,
                        onValueChange = { cloudBaseUrlInput = it },
                        label = { Text("Base URL") },
                        placeholder = { Text(selectedProvider.defaultBaseUrl.ifBlank { "https://api.example.com/v1" }) },
                        leadingIcon = { Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                keyStore.setKey(selectedProvider, cloudKeyInput)
                                cloudKeySavedFlag = keyStore.hasKey(selectedProvider)
                                scope.launch {
                                    preferencesRepository.update {
                                        it.cloudModelId(cloudModelInput.trim())
                                        it.cloudCustomBaseUrl(cloudBaseUrlInput.trim())
                                    }
                                }
                                cloudKeyStatusMsg = if (cloudKeySavedFlag) {
                                    "Saved securely (${SettingsLogic.maskApiKey(cloudKeyInput)})"
                                } else {
                                    "Key cleared."
                                }
                            },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        ) {
                            Text("Save")
                        }
                        OutlinedButton(
                            onClick = {
                                keyStore.setKey(selectedProvider, "")
                                cloudKeyInput = ""
                                cloudKeySavedFlag = false
                                cloudKeyStatusMsg = "Cleared from Keystore."
                            },
                            shape = RoundedCornerShape(50)
                        ) {
                            Text("Clear Key")
                        }
                        cloudKeyStatusMsg?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.labelSmall,
                                color = JarvisColors.Emerald,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // 7. ABOUT
            SettingsCard(title = "About") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Jarvis · Created by Kanhaiya Mishra",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "MIT License · github.com/Kanhaiyamisra/Jarvis",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Third-party runtime credits: ggml-org/llama.cpp (${LlamaServerArgsBuilder.PINNED_ENGINE_TAG}), Arm KleidiAI, Pi Coding Agent, k2-fsa/sherpa-onnx, PocketPal-inspired Hugging Face GGUF discovery, Liquid AI LFM Open License v1.0, Qwen / Spark-X / Nanbeige (Apache 2.0), and Google FunctionGemma (Gemma Terms).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SettingsCard(
    title: String? = null,
    content: @Composable () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
            content()
        }
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant,
        modifier = Modifier.padding(vertical = 12.dp)
    )
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SegmentedOptionRow(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(50))
                        .clickable { onSelect(index) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                        }
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactSelectChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1
            )
        },
        shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
            selectedLabelColor = MaterialTheme.colorScheme.primary
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = MaterialTheme.colorScheme.outline,
            selectedBorderColor = MaterialTheme.colorScheme.primary
        )
    )
}

private fun launchSettingsSafely(context: android.content.Context, action: String) {
    val launched = runCatching {
        context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
    if (!launched) {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
