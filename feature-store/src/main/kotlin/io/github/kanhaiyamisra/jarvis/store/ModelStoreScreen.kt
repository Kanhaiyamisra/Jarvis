package io.github.kanhaiyamisra.jarvis.store

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kanhaiyamisra.jarvis.common.data.PreferencesRepository
import io.github.kanhaiyamisra.jarvis.common.model.CuratedCatalog
import io.github.kanhaiyamisra.jarvis.common.model.CuratedModelSpec
import io.github.kanhaiyamisra.jarvis.common.model.InstalledModel
import io.github.kanhaiyamisra.jarvis.common.model.JarvisPreferences
import io.github.kanhaiyamisra.jarvis.common.model.ModelCategory
import io.github.kanhaiyamisra.jarvis.common.model.Qwen4bVariant
import io.github.kanhaiyamisra.jarvis.common.model.VoicePackSpec
import io.github.kanhaiyamisra.jarvis.common.theme.JarvisColors
import io.github.kanhaiyamisra.jarvis.engine.EngineState
import io.github.kanhaiyamisra.jarvis.hardware.ContextBudgetResult
import io.github.kanhaiyamisra.jarvis.hardware.MemoryTelemetry
import io.github.kanhaiyamisra.jarvis.hardware.RamFitBadge
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Clean Material 3 Model Store supporting:
 * - Curated local models with live RAM fit badges (`ContextBudgetCalculator` + `/proc/meminfo`)
 * - Explicit PocketPal-style Load / Offload (Unload) controls + live RAM residency
 * - Automatic companion `mmproj` bundling, per-model Vision ON/OFF (Text-Only), and 3-mode `Qwen3.5-4B`
 * - Live Hugging Face GGUF discovery & repo tree inspection
 * - Optional Sherpa-ONNX Voice Packs (`Whisper Tiny`, `Piper EN`, `Kokoro-82M`)
 * - Resumable pinned download card (`Pause` / `Resume` / `Cancel` + speed + ETA)
 * - SAF `.gguf` import trigger
 */
@Composable
fun ModelStoreScreen(
    preferences: JarvisPreferences,
    preferencesRepository: PreferencesRepository,
    installedModels: List<InstalledModel>,
    installedVoicePacks: Set<String>,
    downloadManager: ModelDownloadManager,
    onImportGgufClick: () -> Unit,
    modifier: Modifier = Modifier,
    initialCategory: ModelCategory = ModelCategory.CODING_EVERYDAY,
    engineState: EngineState = EngineState.Idle,
    onLoadModel: ((InstalledModel) -> Unit)? = null,
    onOffloadModel: (() -> Unit)? = null,
    onToggleModelVision: ((modelId: String, disableVision: Boolean) -> Unit)? = null,
    apiClient: HuggingFaceApiClient = remember { HuggingFaceApiClient() },
    onBackClick: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedCategory by remember(initialCategory) { mutableStateOf(initialCategory) }
    var searchQuery by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searchResults by remember { mutableStateOf<List<HfModelSummary>>(emptyList()) }

    // Per-card local choices (Qwen3.5-4B mode synced with persisted preference; Nanbeige alt quant toggle)
    var nanbeigeUseQ4 by remember { mutableStateOf(false) }

    // Live /proc/meminfo snapshot refreshed every 3s for honest RAM fit badges
    var memSnapshot by remember { mutableStateOf(MemoryTelemetry.snapshot(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            memSnapshot = MemoryTelemetry.snapshot(context)
            delay(3000L)
        }
    }

    // Active downloads from WorkManager
    val activeDownloads by downloadManager.activeDownloads.collectAsState()
    val pinnedDownload = remember(activeDownloads) {
        activeDownloads.values.firstOrNull { it.isRunning }
            ?: activeDownloads.values.firstOrNull { it.status == ModelDownloadWorker.STATUS_PAUSED }
            ?: activeDownloads.values.firstOrNull { it.status == ModelDownloadWorker.STATUS_FAILED }
    }

    // HF repo file inspection dialog state
    var inspectingRepo by remember { mutableStateOf<HfModelSummary?>(null) }
    var inspectingLoading by remember { mutableStateOf(false) }
    var inspectingError by remember { mutableStateOf<String?>(null) }
    var inspectingFiles by remember { mutableStateOf<List<HfRepoFile>>(emptyList()) }

    // Delete confirmation state
    var modelPendingDelete by remember { mutableStateOf<InstalledModel?>(null) }
    var voicePackPendingDelete by remember { mutableStateOf<VoicePackSpec?>(null) }

    // Debounced live Hugging Face GGUF search
    LaunchedEffect(searchQuery, preferences.offlineOnlyMode) {
        val trimmed = searchQuery.trim()
        if (trimmed.length < 2) {
            searchResults = emptyList()
            searchError = null
            isSearching = false
            return@LaunchedEffect
        }
        if (preferences.offlineOnlyMode) {
            searchResults = emptyList()
            searchError = "Offline-Only (Airgap) mode is ON — turn it off in Settings to search Hugging Face."
            isSearching = false
            return@LaunchedEffect
        }
        isSearching = true
        searchError = null
        delay(450L)
        apiClient.searchGgufModels(trimmed)
            .onSuccess { list ->
                searchResults = list
                searchError = if (list.isEmpty()) "No GGUF repositories matched \"$trimmed\"." else null
            }
            .onFailure { err ->
                searchResults = emptyList()
                searchError = err.message ?: "Unable to reach Hugging Face."
            }
        isSearching = false
    }

    val installedById = remember(installedModels) { installedModels.associateBy { it.id } }
    val curatedIds = remember { CuratedCatalog.MODELS.map { it.id }.toSet() }
    val customInstalled = remember(installedModels) {
        installedModels.filter { it.id !in curatedIds }
    }
    val categoryModels = remember(selectedCategory) {
        CuratedCatalog.MODELS.filter { it.category == selectedCategory }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (onBackClick != null) {
                    IconButton(onClick = onBackClick, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                    text = "Model Store",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = onImportGgufClick,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Import .gguf",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Live HF search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                placeholder = {
                    Text(
                        text = "Search Hugging Face GGUF (unsloth, bartowski…)",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (preferences.offlineOnlyMode) Icons.Rounded.WifiOff else Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                trailingIcon = {
                    when {
                        isSearching -> CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        searchQuery.isNotEmpty() -> IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear search",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline
                )
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Category filter tabs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ModelCategory.entries.forEach { category ->
                    val isSelected = selectedCategory == category
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                        border = if (isSelected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable { selectedCategory = category }
                    ) {
                        Text(
                            text = category.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Scrollable content list
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 6.dp,
                    bottom = if (pinnedDownload != null) 128.dp else 24.dp
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Live RAM indicator strip
                item(key = "ram_strip") {
                    LiveRamBanner(
                        availableMiB = memSnapshot.availableMiB,
                        totalMiB = memSnapshot.totalMiB,
                        kvQuantLabel = preferences.kvQuant.llamaFlag
                    )
                }

                // Live HF Search Results (shown when query is active)
                if (searchQuery.trim().length >= 2) {
                    item(key = "hf_header") {
                        Text(
                            text = "Hugging Face Results",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }

                    searchError?.let { msg ->
                        item(key = "hf_error") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        }
                    }

                    items(searchResults, key = { "hf_${it.repoId}" }) { repo ->
                        HfSearchResultCard(
                            summary = repo,
                            onInspectClick = {
                                inspectingRepo = repo
                                inspectingLoading = true
                                inspectingError = null
                                inspectingFiles = emptyList()
                                scope.launch {
                                    apiClient.listRepoFiles(repo.repoId)
                                        .onSuccess { files -> inspectingFiles = files }
                                        .onFailure { err -> inspectingError = err.message ?: "Unable to read repo tree." }
                                    inspectingLoading = false
                                }
                            }
                        )
                    }

                    item(key = "hf_divider") {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                }

                // Voice Packs tab
                if (selectedCategory == ModelCategory.VOICE_PACKS) {
                    item(key = "builtin_voice_card") {
                        BuiltInVoiceCard(
                            sttActive = preferences.voiceSttEngine == "builtin",
                            ttsActive = preferences.voiceTtsEngine == "builtin",
                            onUseBuiltIn = {
                                scope.launch {
                                    preferencesRepository.update {
                                        it.voiceSttEngine("builtin")
                                        it.voiceTtsEngine("builtin")
                                    }
                                }
                            }
                        )
                    }

                    items(CuratedCatalog.VOICE_PACKS, key = { it.id }) { pack ->
                        val isInstalled = pack.id in installedVoicePacks
                        val isSelected = if (pack.type == "STT") {
                            preferences.voiceSttEngine == pack.id
                        } else {
                            preferences.voiceTtsEngine == pack.id
                        }
                        VoicePackCard(
                            pack = pack,
                            isInstalled = isInstalled,
                            isSelected = isSelected,
                            downloadState = activeDownloads[pack.id],
                            offlineMode = preferences.offlineOnlyMode,
                            onDownload = { downloadManager.enqueueVoicePackDownload(pack) },
                            onPause = { downloadManager.pauseDownload(pack.id) },
                            onResume = { downloadManager.resumeDownload(pack.id) },
                            onSelect = {
                                scope.launch {
                                    preferencesRepository.update {
                                        if (pack.type == "STT") it.voiceSttEngine(pack.id)
                                        else it.voiceTtsEngine(pack.id)
                                    }
                                }
                            },
                            onDelete = { voicePackPendingDelete = pack }
                        )
                    }
                } else {
                    // Imported / HF installed models shown cleanly inside Coding & Everyday
                    if (selectedCategory == ModelCategory.CODING_EVERYDAY && customInstalled.isNotEmpty()) {
                        item(key = "custom_installed_header") {
                            Text(
                                text = "Installed Local & Community Models",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        items(customInstalled, key = { "custom_${it.id}" }) { model ->
                            InstalledCustomModelCard(
                                model = model,
                                isActive = preferences.activeCodingModelId == model.id ||
                                    preferences.activeAssistantModelId == model.id,
                                availableRamBytes = memSnapshot.availableBytes,
                                preferences = preferences,
                                engineState = engineState,
                                onLoad = onLoadModel?.let { fn -> { fn(model) } },
                                onOffload = onOffloadModel,
                                onToggleVision = { disableVision ->
                                    if (onToggleModelVision != null) {
                                        onToggleModelVision(model.id, disableVision)
                                    } else {
                                        scope.launch { preferencesRepository.update { it.setModelVisionDisabled(model.id, disableVision) } }
                                    }
                                },
                                onSetActive = {
                                    scope.launch {
                                        preferencesRepository.update {
                                            if (model.category == ModelCategory.FAST_ASSISTANT) {
                                                it.activeAssistantModelId(model.id)
                                            } else {
                                                it.activeCodingModelId(model.id)
                                            }
                                        }
                                    }
                                },
                                onDelete = { modelPendingDelete = model }
                            )
                        }
                    }

                    // Curated models for active tab
                    items(categoryModels, key = { it.id }) { spec ->
                        val installed = installedById[spec.id]
                        val isActive = if (spec.category == ModelCategory.FAST_ASSISTANT) {
                            preferences.activeAssistantModelId == spec.id
                        } else {
                            preferences.activeCodingModelId == spec.id
                        }
                        val useAlt = spec.id == "nanbeige4.3-3b" && nanbeigeUseQ4
                        val budget = StoreContextEstimator.estimateForCurated(
                            spec = spec,
                            availableRamBytes = memSnapshot.availableBytes,
                            kvQuant = preferences.kvQuant,
                            qwen4bVariant = preferences.qwen4bVariant,
                            useAltQuant = useAlt,
                            installed = installed
                        )

                        CuratedModelCard(
                            spec = spec,
                            installedModel = installed,
                            isActive = isActive,
                            budget = budget,
                            downloadState = activeDownloads[spec.id],
                            qwen4bVariant = preferences.qwen4bVariant,
                            nanbeigeUseQ4 = nanbeigeUseQ4,
                            offlineMode = preferences.offlineOnlyMode,
                            engineState = engineState,
                            visionDisabled = spec.id in preferences.visionDisabledModelIds,
                            onSelectQwen4bVariant = { variant ->
                                scope.launch {
                                    preferencesRepository.update { it.qwen4bVariant(variant) }
                                }
                            },
                            onToggleNanbeigeQuant = { useQ4 -> nanbeigeUseQ4 = useQ4 },
                            onToggleVision = { disableVision ->
                                if (onToggleModelVision != null) {
                                    onToggleModelVision(spec.id, disableVision)
                                } else {
                                    scope.launch { preferencesRepository.update { it.setModelVisionDisabled(spec.id, disableVision) } }
                                }
                            },
                            onLoad = installed?.let { m -> onLoadModel?.let { fn -> { fn(m) } } },
                            onOffload = onOffloadModel,
                            onDownload = {
                                val target = HuggingFaceApiClient.buildCuratedDownloadTarget(
                                    spec = spec,
                                    qwen4bVariant = preferences.qwen4bVariant,
                                    useAltQuant = useAlt
                                )
                                downloadManager.enqueueModelDownload(target)
                            },
                            onPause = { downloadManager.pauseDownload(spec.id) },
                            onResume = {
                                val target = HuggingFaceApiClient.buildCuratedDownloadTarget(
                                    spec = spec,
                                    qwen4bVariant = preferences.qwen4bVariant,
                                    useAltQuant = useAlt
                                )
                                downloadManager.enqueueModelDownload(target)
                            },
                            onSetActive = {
                                scope.launch {
                                    preferencesRepository.update {
                                        if (spec.category == ModelCategory.FAST_ASSISTANT) {
                                            it.activeAssistantModelId(spec.id)
                                        } else {
                                            it.activeCodingModelId(spec.id)
                                        }
                                    }
                                }
                            },
                            onDelete = {
                                installed?.let { modelPendingDelete = it }
                            }
                        )
                    }
                }
            }
        }

        // Pinned resumable download progress card (matches mockup bottom card)
        pinnedDownload?.let { active ->
            PinnedDownloadCard(
                state = active,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                onPause = { downloadManager.pauseDownload(active.targetId) },
                onResume = {
                    val curatedMatch = CuratedCatalog.MODELS.firstOrNull { it.id == active.targetId }
                    val voiceMatch = CuratedCatalog.VOICE_PACKS.firstOrNull { it.id == active.targetId }
                    when {
                        curatedMatch != null -> {
                            val target = HuggingFaceApiClient.buildCuratedDownloadTarget(
                                spec = curatedMatch,
                                qwen4bVariant = preferences.qwen4bVariant,
                                useAltQuant = curatedMatch.id == "nanbeige4.3-3b" && nanbeigeUseQ4
                            )
                            downloadManager.enqueueModelDownload(target)
                        }
                        voiceMatch != null -> downloadManager.enqueueVoicePackDownload(voiceMatch)
                        else -> downloadManager.resumeDownload(active.targetId)
                    }
                },
                onCancel = { downloadManager.cancelDownload(active.targetId, deletePartial = true) },
                onDismiss = { downloadManager.dismissDownloadState(active.targetId) }
            )
        }
    }

    // Hugging Face repo file picker dialog (auto-selects best quant + companion mmproj)
    inspectingRepo?.let { repo ->
        HfRepoFilesDialog(
            repo = repo,
            loading = inspectingLoading,
            error = inspectingError,
            files = inspectingFiles,
            onDismiss = { inspectingRepo = null },
            onDownloadFile = { mainFile, mmprojFile ->
                val target = HuggingFaceApiClient.buildHfDownloadTarget(
                    repoId = repo.repoId,
                    mainFile = mainFile,
                    mmprojFile = mmprojFile
                )
                downloadManager.enqueueModelDownload(target)
                inspectingRepo = null
            }
        )
    }

    // Delete model confirmation dialog
    modelPendingDelete?.let { model ->
        AlertDialog(
            onDismissRequest = { modelPendingDelete = null },
            title = { Text("Delete ${model.displayName}?") },
            text = {
                val total = formatBytesCompact(model.fileSizeBytes + model.mmprojSizeBytes)
                Text("This removes the GGUF weights${if (model.mmprojPath != null) " and companion mmproj" else ""} ($total) from device storage.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch { downloadManager.deleteInstalledModel(model) }
                        modelPendingDelete = null
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { modelPendingDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Delete voice pack confirmation dialog
    voicePackPendingDelete?.let { pack ->
        AlertDialog(
            onDismissRequest = { voicePackPendingDelete = null },
            title = { Text("Delete ${pack.displayName}?") },
            text = { Text("Removes downloaded files (${pack.sizeLabel}) and reverts to Android built-in offline voice if active.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch { downloadManager.deleteVoicePack(pack.id) }
                        voicePackPendingDelete = null
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { voicePackPendingDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun LiveRamBanner(
    availableMiB: Long,
    totalMiB: Long,
    kvQuantLabel: String
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Memory,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "Live free RAM: ${"%.1f".format(Locale.US, availableMiB / 1024.0)} / ${"%.1f".format(Locale.US, totalMiB / 1024.0)} GB · KV: $kvQuantLabel",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CuratedModelCard(
    spec: CuratedModelSpec,
    installedModel: InstalledModel?,
    isActive: Boolean,
    budget: ContextBudgetResult,
    downloadState: ActiveDownloadState?,
    qwen4bVariant: Qwen4bVariant,
    nanbeigeUseQ4: Boolean,
    offlineMode: Boolean,
    engineState: EngineState,
    visionDisabled: Boolean,
    onSelectQwen4bVariant: (Qwen4bVariant) -> Unit,
    onToggleNanbeigeQuant: (Boolean) -> Unit,
    onToggleVision: (Boolean) -> Unit,
    onLoad: (() -> Unit)?,
    onOffload: (() -> Unit)?,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onSetActive: () -> Unit,
    onDelete: () -> Unit
) {
    val isInstalled = installedModel != null
    val isRunning = downloadState?.isRunning == true
    val isPaused = downloadState?.status == ModelDownloadWorker.STATUS_PAUSED

    val displayedSizeText = when {
        spec.id == HuggingFaceApiClient.QWEN4B_ID && qwen4bVariant == Qwen4bVariant.TEXT_ONLY ->
            "2.74 GB · Q4_K_M · Text-Only (Saves ~500 MB)"
        spec.id == HuggingFaceApiClient.QWEN4B_ID && qwen4bVariant == Qwen4bVariant.MTP_SPEED ->
            "2.83 GB · Q4_K_M · MTP Speed"
        spec.id == HuggingFaceApiClient.QWEN4B_ID && qwen4bVariant == Qwen4bVariant.VISION ->
            "2.74 GB + 0.51 GB mmproj · Vision"
        spec.id == "nanbeige4.3-3b" && nanbeigeUseQ4 ->
            "2.57 GB · Q4_K_M · Looped 22×2"
        spec.id == "nanbeige4.3-3b" ->
            "2.07 GB · IQ3_S · Looped 22×2"
        else -> spec.subtitle
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (isActive) 1.5.dp else 1.dp,
            color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = spec.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = displayedSizeText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                // Right-aligned primary action when mode choice is not inline at bottom
                if (!spec.requiresModeChoice) {
                    ModelActionButton(
                        isInstalled = isInstalled,
                        isActive = isActive,
                        isRunning = isRunning,
                        isPaused = isPaused,
                        progressPercent = downloadState?.progressPercent ?: 0,
                        offlineMode = offlineMode,
                        label = "Download",
                        onDownload = onDownload,
                        onPause = onPause,
                        onResume = onResume,
                        onSetActive = onSetActive
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Badges row
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RamFitPill(budget = budget)
                NeutralPill(text = if (budget.safeRecommendedContext > 0) "Safe: ${budget.safeRecommendedContext / 1024}k ctx" else spec.estimatedContextLabel)
                NeutralPill(text = spec.licenseLabel)

                if (spec.mmprojFileName != null && !spec.requiresModeChoice) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = JarvisColors.Indigo.copy(alpha = 0.14f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PhotoCamera,
                                contentDescription = null,
                                tint = JarvisColors.Indigo,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "Auto-Vision mmproj bundled",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = JarvisColors.Indigo
                            )
                        }
                    }
                }

                if (spec.highKvWarning) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = JarvisColors.Amber.copy(alpha = 0.16f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = Color(0xFFB45309),
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "High KV · 44 passes",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFB45309)
                            )
                        }
                    }
                }
            }

            if (spec.notes.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = spec.notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Explicit Nanbeige4.3-3B quant toggle
            if (spec.id == "nanbeige4.3-3b") {
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChipPill(
                        label = "IQ3_S (2.07 GB)",
                        selected = !nanbeigeUseQ4,
                        onClick = { onToggleNanbeigeQuant(false) }
                    )
                    ChoiceChipPill(
                        label = "Q4_K_M (2.57 GB)",
                        selected = nanbeigeUseQ4,
                        onClick = { onToggleNanbeigeQuant(true) }
                    )
                }
            }

            // Explicit Qwen3.5-4B 3-mode mutual-exclusion choice
            if (spec.requiresModeChoice) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Choose mode (mutually exclusive)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    ModelActionButton(
                        isInstalled = isInstalled,
                        isActive = isActive,
                        isRunning = isRunning,
                        isPaused = isPaused,
                        progressPercent = downloadState?.progressPercent ?: 0,
                        offlineMode = offlineMode,
                        label = "Get",
                        onDownload = onDownload,
                        onPause = onPause,
                        onResume = onResume,
                        onSetActive = onSetActive
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Qwen4bVariant.entries.forEach { variant ->
                        ChoiceChipPill(
                            label = variant.label,
                            selected = qwen4bVariant == variant,
                            leadingIcon = when {
                                qwen4bVariant == variant -> Icons.Rounded.Check
                                variant == Qwen4bVariant.MTP_SPEED -> Icons.Rounded.Speed
                                variant == Qwen4bVariant.VISION -> Icons.Rounded.PhotoCamera
                                else -> Icons.Rounded.Memory
                            },
                            onClick = { onSelectQwen4bVariant(variant) }
                        )
                    }
                }
            }

            // Per-model Vision ON/OFF (Text-Only Mode) toggle for any VL model with mmproj
            if (!spec.requiresModeChoice && (installedModel?.mmprojPath != null || spec.mmprojFileName != null)) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChoiceChipPill(
                        label = "Vision + mmproj",
                        selected = !visionDisabled,
                        leadingIcon = Icons.Rounded.PhotoCamera,
                        onClick = { onToggleVision(false) }
                    )
                    ChoiceChipPill(
                        label = "Text-Only (Saves RAM)",
                        selected = visionDisabled,
                        leadingIcon = Icons.Rounded.Memory,
                        onClick = { onToggleVision(true) }
                    )
                }
            }

            // Installed footer actions: Live RAM Residency + Load/Offload + Delete
            if (isInstalled && installedModel != null) {
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.height(8.dp))
                val isLoadedHere = engineState is EngineState.Ready &&
                    (engineState.modelFilePath == installedModel.filePath || engineState.modelName == installedModel.displayName)
                val isStartingHere = engineState is EngineState.Starting &&
                    engineState.modelName == installedModel.displayName
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = if (isLoadedHere) JarvisColors.Emerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = buildString {
                            when {
                                isLoadedHere -> append("Loaded · ${engineState.loadedRssMb} MB RAM")
                                isStartingHere -> append("Loading… ${engineState.stage}")
                                else -> append("Unloaded · 0 MB")
                            }
                            append(" · ${formatBytesCompact(installedModel.fileSizeBytes)}")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isLoadedHere) JarvisColors.Emerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isLoadedHere && onOffload != null) {
                        OutlinedButton(
                            onClick = onOffload,
                            shape = RoundedCornerShape(50),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("Offload", style = MaterialTheme.typography.labelSmall, color = JarvisColors.Amber)
                        }
                    } else if (!isStartingHere && onLoad != null) {
                        Button(
                            onClick = onLoad,
                            shape = RoundedCornerShape(50),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text("Load", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "Delete ${spec.displayName}",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledCustomModelCard(
    model: InstalledModel,
    isActive: Boolean,
    availableRamBytes: Long,
    preferences: JarvisPreferences,
    engineState: EngineState,
    onLoad: (() -> Unit)?,
    onOffload: (() -> Unit)?,
    onToggleVision: (Boolean) -> Unit,
    onSetActive: () -> Unit,
    onDelete: () -> Unit
) {
    val visionDisabled = model.id in preferences.visionDisabledModelIds
    val effectiveMmprojBytes = if (visionDisabled) 0L else model.mmprojSizeBytes
    val budget = remember(model, availableRamBytes, preferences.kvQuant, effectiveMmprojBytes) {
        io.github.kanhaiyamisra.jarvis.hardware.ContextBudgetCalculator.calculate(
            metadata = StoreContextEstimator.installedToMetadata(model),
            availableRamBytes = availableRamBytes,
            selectedKvQuant = preferences.kvQuant,
            mmprojFileBytes = effectiveMmprojBytes
        )
    }
    val isLoadedHere = engineState is EngineState.Ready &&
        (engineState.modelFilePath == model.filePath || engineState.modelName == model.displayName)
    val isStartingHere = engineState is EngineState.Starting &&
        engineState.modelName == model.displayName

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (isActive || isLoadedHere) 1.5.dp else 1.dp,
            color = if (isLoadedHere) JarvisColors.Emerald else if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${model.hfRepoId} · ${formatBytesCompact(model.fileSizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isActive) {
                    NeutralPill(text = "Active", highlight = true)
                } else {
                    Button(
                        onClick = onSetActive,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text("Set Active", style = MaterialTheme.typography.labelLarge)
                    }
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = "Delete ${model.displayName}",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RamFitPill(budget = budget)
                NeutralPill(text = "Arch: ${model.architecture}")
                if (model.mmprojPath != null) NeutralPill(text = if (visionDisabled) "Text-Only" else "Vision mmproj")
                NeutralPill(text = model.licenseLabel)
            }
            if (model.mmprojPath != null) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChoiceChipPill(
                        label = "Vision + mmproj",
                        selected = !visionDisabled,
                        leadingIcon = Icons.Rounded.PhotoCamera,
                        onClick = { onToggleVision(false) }
                    )
                    ChoiceChipPill(
                        label = "Text-Only",
                        selected = visionDisabled,
                        leadingIcon = Icons.Rounded.Memory,
                        onClick = { onToggleVision(true) }
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = when {
                        isLoadedHere -> "Loaded in RAM · ${engineState.loadedRssMb} MB"
                        isStartingHere -> "Loading… ${engineState.stage}"
                        else -> "Unloaded · 0 MB"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isLoadedHere) JarvisColors.Emerald else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (isLoadedHere && onOffload != null) {
                    OutlinedButton(
                        onClick = onOffload,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text("Offload", style = MaterialTheme.typography.labelSmall, color = JarvisColors.Amber)
                    }
                } else if (!isStartingHere && onLoad != null) {
                    Button(
                        onClick = onLoad,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text("Load", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun HfSearchResultCard(
    summary: HfModelSummary,
    onInspectClick: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = summary.modelName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${summary.author} · ${formatCount(summary.downloads)} downloads · ${summary.likes} likes",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(
                onClick = onInspectClick,
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("Files", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun BuiltInVoiceCard(
    sttActive: Boolean,
    ttsActive: Boolean,
    onUseBuiltIn: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (sttActive && ttsActive) 1.5.dp else 1.dp,
            color = if (sttActive && ttsActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Built-in Offline Voice (0 MB)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Uses Android's built-in offline SpeechRecognizer & TTS. Zero extra downloads required.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            if (sttActive && ttsActive) {
                NeutralPill(text = "Active", highlight = true)
            } else {
                TextButton(onClick = onUseBuiltIn) { Text("Use") }
            }
        }
    }
}

@Composable
private fun VoicePackCard(
    pack: VoicePackSpec,
    isInstalled: Boolean,
    isSelected: Boolean,
    downloadState: ActiveDownloadState?,
    offlineMode: Boolean,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onSelect: () -> Unit,
    onDelete: () -> Unit
) {
    val isRunning = downloadState?.isRunning == true
    val isPaused = downloadState?.status == ModelDownloadWorker.STATUS_PAUSED

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (pack.type == "STT") Icons.Rounded.Mic else Icons.Rounded.RecordVoiceOver,
                    contentDescription = null,
                    tint = JarvisColors.Indigo,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pack.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${pack.type} · ${pack.engine.uppercase(Locale.US)} · ${pack.sizeLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                ModelActionButton(
                    isInstalled = isInstalled,
                    isActive = isSelected,
                    isRunning = isRunning,
                    isPaused = isPaused,
                    progressPercent = downloadState?.progressPercent ?: 0,
                    offlineMode = offlineMode,
                    label = "Get",
                    onDownload = onDownload,
                    onPause = onPause,
                    onResume = onResume,
                    onSetActive = onSelect
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = pack.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (isInstalled) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Downloaded in voice_packs/${pack.id}/",
                        style = MaterialTheme.typography.labelSmall,
                        color = JarvisColors.Emerald,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "Delete ${pack.displayName}",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelActionButton(
    isInstalled: Boolean,
    isActive: Boolean,
    isRunning: Boolean,
    isPaused: Boolean,
    progressPercent: Int,
    offlineMode: Boolean,
    label: String,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onSetActive: () -> Unit
) {
    when {
        isRunning -> OutlinedButton(
            onClick = onPause,
            shape = RoundedCornerShape(50),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("$progressPercent%", style = MaterialTheme.typography.labelLarge)
        }
        isPaused -> Button(
            onClick = onResume,
            enabled = !offlineMode,
            shape = RoundedCornerShape(50),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Resume", style = MaterialTheme.typography.labelLarge)
        }
        isActive -> Surface(
            shape = RoundedCornerShape(50),
            color = JarvisColors.Emerald.copy(alpha = 0.16f)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = JarvisColors.Emerald,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "Active",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = JarvisColors.Emerald
                )
            }
        }
        isInstalled -> OutlinedButton(
            onClick = onSetActive,
            shape = RoundedCornerShape(50),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(
                text = "Set Active",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
        else -> Button(
            onClick = onDownload,
            enabled = !offlineMode,
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 7.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun PinnedDownloadCard(
    state: ActiveDownloadState,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isRunning = state.isRunning
    val isPaused = state.status == ModelDownloadWorker.STATUS_PAUSED
    val isFailed = state.status == ModelDownloadWorker.STATUS_FAILED

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        isFailed -> "Failed: ${state.displayName}"
                        isPaused -> "Paused: ${state.displayName}"
                        state.status == ModelDownloadWorker.STATUS_EXTRACTING -> "Unpacking ${state.displayName}"
                        else -> "Downloading ${state.displayName}"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { state.progressFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(RoundedCornerShape(50)),
                    color = if (isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isFailed -> JarvisColors.Red
                                    isPaused -> JarvisColors.Amber
                                    else -> JarvisColors.Emerald
                                }
                            )
                    )
                    Text(
                        text = buildString {
                            if (isFailed) {
                                append(state.message)
                            } else {
                                append("${state.progressPercent}%")
                                if (state.speedMbPerSec > 0.05) {
                                    append(" · ${"%.1f".format(Locale.US, state.speedMbPerSec)} MB/s")
                                }
                                if (state.etaSeconds > 0L) {
                                    append(" · ETA ${formatEta(state.etaSeconds)}")
                                }
                                append(" · Resumable")
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            if (isRunning) {
                Surface(
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    IconButton(onClick = onPause, modifier = Modifier.size(38.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Pause,
                            contentDescription = "Pause download",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else if (isPaused || isFailed) {
                Surface(
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                ) {
                    IconButton(onClick = onResume, modifier = Modifier.size(38.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Resume download",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(4.dp))
            IconButton(
                onClick = if (isFailed) onDismiss else onCancel,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Cancel download",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun HfRepoFilesDialog(
    repo: HfModelSummary,
    loading: Boolean,
    error: String?,
    files: List<HfRepoFile>,
    onDismiss: () -> Unit,
    onDownloadFile: (mainFile: HfRepoFile, mmprojFile: HfRepoFile?) -> Unit
) {
    val ggufFiles = remember(files) { files.filter { it.isGguf && !it.isMmproj } }
    val bestMmproj = remember(files) { HuggingFaceApiClient.selectBestMmproj(files, "Q8_0") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(repo.modelName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(repo.repoId, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        text = {
            when {
                loading -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp),
                    contentAlignment = Alignment.Center
                ) { CircularProgressIndicator() }
                error != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(error, style = MaterialTheme.typography.bodySmall)
                }
                ggufFiles.isEmpty() -> Text(
                    "No downloadable GGUF weight files found on branch main.",
                    style = MaterialTheme.typography.bodySmall
                )
                else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (bestMmproj != null) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = JarvisColors.Indigo.copy(alpha = 0.12f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = JarvisColors.Indigo, modifier = Modifier.size(16.dp))
                                Text(
                                    text = "Auto-bundles ${bestMmproj.fileName} (${formatBytesCompact(bestMmproj.exactSizeBytes)})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = JarvisColors.Indigo
                                )
                            }
                        }
                    }
                    ggufFiles.take(8).forEach { file ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onDownloadFile(file, bestMmproj) }
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.fileName,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = formatBytesCompact(file.exactSizeBytes),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = "Download",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun RamFitPill(budget: ContextBudgetResult) {
    val (label, bg, fg) = when (budget.ramFitBadge) {
        RamFitBadge.FAST_FIT -> Triple("Fast Fit", JarvisColors.Emerald.copy(alpha = 0.16f), Color(0xFF047857))
        RamFitBadge.SAFE_FIT -> Triple("Safe Fit", JarvisColors.TealLight.copy(alpha = 0.16f), MaterialTheme.colorScheme.primary)
        RamFitBadge.TIGHT_FIT -> Triple("Tight Fit", JarvisColors.Amber.copy(alpha = 0.18f), Color(0xFFB45309))
        RamFitBadge.OOM_RISK -> Triple("OOM Risk", JarvisColors.Red.copy(alpha = 0.16f), MaterialTheme.colorScheme.error)
    }
    Surface(shape = RoundedCornerShape(50), color = bg) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun NeutralPill(text: String, highlight: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (highlight) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Medium,
            color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ChoiceChipPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun formatBytesCompact(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 1.0) "%.2f GB".format(Locale.US, gb)
    else "%.0f MB".format(Locale.US, bytes / (1024.0 * 1024.0))
}

private fun formatCount(value: Long): String = when {
    value >= 1_000_000L -> "%.1fM".format(Locale.US, value / 1_000_000.0)
    value >= 1_000L -> "%.1fK".format(Locale.US, value / 1_000.0)
    else -> value.toString()
}

private fun formatEta(seconds: Long): String = when {
    seconds < 60L -> "${seconds}s"
    seconds < 3600L -> "${seconds / 60}m ${seconds % 60}s"
    else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
}
