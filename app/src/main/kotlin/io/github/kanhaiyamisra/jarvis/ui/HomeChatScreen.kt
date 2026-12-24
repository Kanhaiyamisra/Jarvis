package io.github.kanhaiyamisra.jarvis.ui

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kanhaiyamisra.jarvis.ChatMessageUi
import io.github.kanhaiyamisra.jarvis.ChatUiState
import io.github.kanhaiyamisra.jarvis.common.model.AppMode
import io.github.kanhaiyamisra.jarvis.common.model.JarvisPreferences
import io.github.kanhaiyamisra.jarvis.common.runtime.ApprovalDecision
import io.github.kanhaiyamisra.jarvis.common.runtime.PendingApproval
import io.github.kanhaiyamisra.jarvis.common.theme.JarvisColors
import io.github.kanhaiyamisra.jarvis.engine.EngineState
import io.github.kanhaiyamisra.jarvis.settings.ImagePreprocessor
import io.github.kanhaiyamisra.jarvis.workspace.EngineDiagnosticErrorCard
import java.util.Locale

@Composable
fun HomeChatScreen(
    prefs: JarvisPreferences,
    chatState: ChatUiState,
    engineState: EngineState = EngineState.Idle,
    pendingApprovals: List<PendingApproval>,
    attachedImages: List<Uri>,
    composerText: String,
    isListeningVoice: Boolean,
    onComposerChange: (String) -> Unit,
    onModeSwitch: (AppMode) -> Unit,
    onToggleWebSearch: () -> Unit,
    onToggleOfflineOnly: () -> Unit,
    onToggleDeepThink: () -> Unit,
    onLoadActiveModel: () -> Unit = {},
    onOffloadEngine: () -> Unit = {},
    onRetryEngine: () -> Unit = {},
    onFallback4096: () -> Unit = {},
    onSend: () -> Unit,
    onStop: () -> Unit,
    onPickGalleryImages: () -> Unit,
    onCaptureCamera: () -> Unit,
    onRemoveImage: (Uri) -> Unit,
    onMicClick: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenStore: () -> Unit,
    onOpenSettings: () -> Unit,
    onApprovalDecision: (String, ApprovalDecision) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val listState = rememberLazyListState()
    var showAttachMenu by remember { mutableStateOf(false) }
    var showDrawerMenu by remember { mutableStateOf(false) }

    LaunchedEffect(chatState.messages.size) {
        if (chatState.messages.isNotEmpty()) {
            listState.animateScrollToItem(chatState.messages.lastIndex)
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
        ) {
            // Top bar matching approved mockup #4 (Assistant | Workspace switcher)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box {
                    IconButton(onClick = { showDrawerMenu = true }) {
                        Icon(Icons.Rounded.Menu, contentDescription = "Menu")
                    }
                    DropdownMenu(expanded = showDrawerMenu, onDismissRequest = { showDrawerMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Model Store") },
                            leadingIcon = { Icon(Icons.Rounded.Storefront, null) },
                            onClick = { showDrawerMenu = false; onOpenStore() }
                        )
                        DropdownMenuItem(
                            text = { Text("Settings") },
                            leadingIcon = { Icon(Icons.Rounded.Settings, null) },
                            onClick = { showDrawerMenu = false; onOpenSettings() }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(if (prefs.offlineOnlyMode) "Disable Offline-Only" else "Enable Offline-Only")
                            },
                            leadingIcon = { Icon(Icons.Rounded.WifiOff, null) },
                            onClick = { showDrawerMenu = false; onToggleOfflineOnly() }
                        )
                    }
                }

                Spacer(Modifier.weight(1f))

                // Dual-Mode Pill Switcher
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(modifier = Modifier.padding(3.dp)) {
                        AppMode.entries.forEach { mode ->
                            val selected = prefs.appMode == mode
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { onModeSwitch(mode) }
                            ) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.weight(1f))

                IconButton(onClick = onOpenFiles) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = "Project Files")
                }
                IconButton(onClick = onOpenTerminal) {
                    Icon(Icons.Rounded.Terminal, contentDescription = "Terminal")
                }
            }

            // Persistent Active Engine Pill: live RAM residency, Load/Offload, TTFT/Prefill/Decode + Web Search toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val (engDotColor, engSummary, isLoaded) = when (engineState) {
                    is EngineState.Ready -> {
                        val t = engineState.telemetry
                        val metrics = buildList {
                            add("${engineState.loadedRssMb} MB")
                            if (t.ttftMs != null) add("${t.ttftMs}ms TTFT")
                            if (t.prefillTps != null) add(String.format(Locale.US, "P:%.0f", t.prefillTps))
                            if (t.decodeTps != null) add(String.format(Locale.US, "%.1f t/s", t.decodeTps))
                            if (engineState.contextSize > 0) add("${t.ctxUsed}/${engineState.contextSize}")
                        }.joinToString(" · ")
                        Triple(JarvisColors.Emerald, "Loaded: ${engineState.modelName} · $metrics", true)
                    }
                    is EngineState.Starting -> Triple(
                        JarvisColors.Amber,
                        "${engineState.stage}… (${engineState.elapsedMs / 1000}s)",
                        false
                    )
                    is EngineState.Error -> Triple(
                        JarvisColors.Red,
                        "Engine error · tap Retry",
                        false
                    )
                    else -> Triple(
                        MaterialTheme.colorScheme.outline,
                        "Unloaded · 0 MB · ${chatState.activeModelLabel}",
                        false
                    )
                }

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        1.dp,
                        if (isLoaded) JarvisColors.Emerald.copy(alpha = 0.5f)
                        else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier.clickable { onOpenStore() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(engDotColor)
                        )
                        Text(
                            text = engSummary,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    }
                }

                if (isLoaded) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = JarvisColors.Amber.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, JarvisColors.Amber.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onOffloadEngine() }
                    ) {
                        Text(
                            text = "Offload",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = JarvisColors.Amber,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                } else if (engineState !is EngineState.Starting) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onLoadActiveModel() }
                    ) {
                        Text(
                            text = "Load",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }

                val webActive = prefs.webSearchEnabled && !prefs.offlineOnlyMode
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        1.dp,
                        if (webActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                        else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier.clickable { onToggleWebSearch() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        prefs.offlineOnlyMode -> JarvisColors.Amber
                                        webActive -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.outline
                                    }
                                )
                        )
                        Text(
                            text = when {
                                prefs.offlineOnlyMode -> "Offline-Only"
                                webActive -> "Web Search ON"
                                else -> "Web Search OFF"
                            },
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }

            // Actionable Engine Error Card (zero silent hangs!)
            if (engineState is EngineState.Error) {
                Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                    EngineDiagnosticErrorCard(
                        errorMessage = engineState.message,
                        logs = engineState.recentLogs,
                        onRetry = onRetryEngine,
                        onFallback4096 = onFallback4096,
                        onCopy = {
                            val clip = context.getSystemService(android.content.ClipboardManager::class.java)
                            val diag = buildString {
                                appendLine("Jarvis Engine Error: ${engineState.message}")
                                engineState.exitCode?.let { appendLine("ExitCode: $it") }
                                engineState.signalName?.let { appendLine("Signal: $it") }
                                engineState.recentLogs.forEach { appendLine(it) }
                            }
                            clip?.setPrimaryClip(android.content.ClipData.newPlainText("Jarvis Diagnostics", diag))
                        }
                    )
                }
            }

            // Chat stream + Inline Approval Cards
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (chatState.messages.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 56.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                            Text(
                                text = "Hi ${prefs.userName.ifBlank { "there" }}, how can I help?",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Offline-first Assistant · Instant device actions · Zero cloud required",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                QuickChip("What time & battery?") { onComposerChange("what time and battery status"); }
                                QuickChip("Turn on flashlight") { onComposerChange("turn on flashlight") }
                                QuickChip("Model Store", onClick = onOpenStore)
                            }
                        }
                    }
                }

                items(chatState.messages, key = { it.id }) { msg ->
                    ChatBubble(msg)
                }

                items(pendingApprovals, key = { it.id }) { approval ->
                    ApprovalCard(approval, onApprovalDecision)
                }

                chatState.statusNote?.let { note ->
                    item {
                        Text(
                            text = note,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                }
            }

            // Multi-image attachment strip + estimated vision token badge
            if (attachedImages.isNotEmpty()) {
                val perImageTokens = ImagePreprocessor.estimateVisionTokens(1024, 1024, prefs.imageMaxResolution)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    attachedImages.forEach { uri ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Rounded.Image, null, modifier = Modifier.size(16.dp))
                                Text(
                                    text = uri.lastPathSegment?.takeLast(14) ?: "image",
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "Remove image",
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable { onRemoveImage(uri) }
                                )
                            }
                        }
                    }
                    Text(
                        text = "~${perImageTokens * attachedImages.size} vision tokens (${prefs.imageMaxResolution.label})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            // Floating bottom composer (matching approved mockup #4)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                shape = RoundedCornerShape(26.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box {
                        IconButton(onClick = { showAttachMenu = true }) {
                            Icon(Icons.Rounded.Add, contentDescription = "Attach")
                        }
                        DropdownMenu(expanded = showAttachMenu, onDismissRequest = { showAttachMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Take photo (Camera)") },
                                leadingIcon = { Icon(Icons.Rounded.CameraAlt, null) },
                                onClick = { showAttachMenu = false; onCaptureCamera() }
                            )
                            DropdownMenuItem(
                                text = { Text("Choose images (Gallery)") },
                                leadingIcon = { Icon(Icons.Rounded.Image, null) },
                                onClick = { showAttachMenu = false; onPickGalleryImages() }
                            )
                            DropdownMenuItem(
                                text = { Text("Browse Project Files") },
                                leadingIcon = { Icon(Icons.Rounded.FolderOpen, null) },
                                onClick = { showAttachMenu = false; onOpenFiles() }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = composerText,
                        onValueChange = onComposerChange,
                        placeholder = {
                            Text(
                                "Ask Jarvis or run a task…",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        },
                        modifier = Modifier.weight(1f),
                        maxLines = 4,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent
                        )
                    )

                    // 1-tap Deep Think toggle (Non-Thinking default)
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (prefs.deepThinkEnabled) {
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.2f)
                        } else Color.Transparent,
                        border = BorderStroke(
                            1.dp,
                            if (prefs.deepThinkEnabled) MaterialTheme.colorScheme.secondary
                            else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onToggleDeepThink() }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Psychology,
                                contentDescription = "Deep Think",
                                modifier = Modifier.size(15.dp),
                                tint = if (prefs.deepThinkEnabled) MaterialTheme.colorScheme.secondary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Think",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (prefs.deepThinkEnabled) MaterialTheme.colorScheme.secondary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.width(4.dp))

                    val hasText = composerText.isNotBlank() || attachedImages.isNotEmpty()
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    chatState.isGenerating -> MaterialTheme.colorScheme.error
                                    isListeningVoice -> MaterialTheme.colorScheme.secondary
                                    else -> MaterialTheme.colorScheme.primary
                                }
                            )
                            .clickable {
                                when {
                                    chatState.isGenerating -> onStop()
                                    hasText -> onSend()
                                    else -> onMicClick()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = when {
                                chatState.isGenerating -> Icons.Rounded.Stop
                                hasText -> Icons.AutoMirrored.Rounded.Send
                                else -> Icons.Rounded.Mic
                            },
                            contentDescription = "Send or Voice",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickChip(label: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable { onClick() }
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun ChatBubble(msg: ChatMessageUi) {
    var expandThinking by remember { mutableStateOf(false) }
    var expandSteps by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (msg.isUser) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (!msg.isUser && msg.thinkingText.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.clickable { expandThinking = !expandThinking }
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Thinking", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                        Icon(
                            if (expandThinking) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    if (expandThinking) {
                        Text(msg.thinkingText, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        if (msg.isUser) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.widthIn(max = 310.dp)
            ) {
                Text(
                    text = msg.text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        } else {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = msg.text.ifBlank { "…" },
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (msg.steps.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.clickable { expandSteps = !expandSteps }
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                                Text(
                                    text = "${msg.steps.size} agent step(s) ${if (expandSteps) "▴" else "▾"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (expandSteps) {
                                    msg.steps.forEach { step ->
                                        Text(
                                            text = "• ${step.toolName}: ${step.title} (${step.durationMs ?: 0L}ms)",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (msg.tokensPerSec != null || msg.contextLabel != null) {
                        val meta = buildList {
                            msg.contextLabel?.let { add(it) }
                            msg.tokensPerSec?.let { add(String.format(Locale.US, "%.1f tok/s", it)) }
                        }.joinToString(" · ")
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ApprovalCard(
    approval: PendingApproval,
    onDecision: (String, ApprovalDecision) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(approval.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "Requires approval",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = approval.detail,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(10.dp)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onDecision(approval.id, ApprovalDecision.ALLOW_ONCE) },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Text(approval.primaryActionLabel, style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = { onDecision(approval.id, ApprovalDecision.ALLOW_SESSION) },
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text("Allow session", style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = { onDecision(approval.id, ApprovalDecision.DENY) },
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text("Deny", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
