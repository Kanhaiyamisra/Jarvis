package io.github.kanhaiyamisra.jarvis.workspace

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Queue
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import io.github.kanhaiyamisra.jarvis.common.theme.JarvisColors
import kotlinx.coroutines.launch
import java.io.File

/**
 * Callbacks bridging the Official Pi Workspace IDE tabs to the app-level engine/orchestrator.
 */
data class PiWorkspaceCallbacks(
    val turns: List<PiChatTurn> = emptyList(),
    val isRunning: Boolean = false,
    val isCompacting: Boolean = false,
    val statusNote: String? = null,
    val contextUsed: Int = 0,
    val contextMax: Int = 8192,
    val thinkingLevel: String = "off",
    val sessionName: String = "",
    val slashCommands: List<PiSlashCommandInfo> = PiRpcClient.BUILTIN_SLASH_COMMANDS,
    val activeEngineLabel: String = "Unloaded · 0 MB",
    val activeEngineLoaded: Boolean = false,
    val engineError: String? = null,
    val engineErrorLogs: List<String> = emptyList(),
    val onSendPrompt: (String) -> Unit = {},
    val onSteer: (String) -> Unit = {},
    val onFollowUp: (String) -> Unit = {},
    val onAbort: () -> Unit = {},
    val onRunSlashCommand: (String) -> Unit = {},
    val onSetThinkingLevel: (String) -> Unit = {},
    val onLoadOrOffloadEngine: () -> Unit = {},
    val onRetryEngine: () -> Unit = {},
    val onFallback4096: () -> Unit = {},
    val onOpenModelStore: () -> Unit = {},
    val onOpenLivePiTui: () -> Unit = {},
    val onForkFromEntry: (String) -> Unit = {},
    val onSwitchSession: (String) -> Unit = {},
    val onReloadEcosystem: () -> Unit = {},
    val onExportHtml: () -> Unit = {}
)

/**
 * Official Pi Agent native RPC tab (ZERO fake chat clone!).
 * Features:
 * - Live context usage bar (`used / contextWindow`) & compaction status
 * - Interactive `/` slash command autocomplete popup
 * - Fast `rg`-backed `@file` fuzzy picker
 * - Rich streaming tool cards (`read`/`write`/`edit`/`bash`/`web_search`) with unified diffs
 * - Mid-turn Steer / Queue Follow-up / Stop (Esc) buttons
 * - Actionable engine error card with Retry / Fallback 4096 / Copy Diagnostics
 */
@Composable
fun PiAgentTabContent(
    projectRoot: File?,
    ecosystem: PiEcosystemManager,
    rgBinary: File?,
    callbacks: PiWorkspaceCallbacks,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    var input by remember { mutableStateOf("") }
    var showAtPicker by remember { mutableStateOf(false) }
    var atQuery by remember { mutableStateOf("") }
    var atFiles by remember { mutableStateOf<List<String>>(emptyList()) }
    var showThinkingMenu by remember { mutableStateOf(false) }
    val context = LocalContext.current

    LaunchedEffect(callbacks.turns.size, callbacks.turns.lastOrNull()?.text?.length) {
        if (callbacks.turns.isNotEmpty()) {
            listState.animateScrollToItem(callbacks.turns.lastIndex)
        }
    }

    LaunchedEffect(input, projectRoot) {
        val lastAt = input.lastIndexOf('@')
        if (lastAt >= 0 && (lastAt == 0 || input[lastAt - 1].isWhitespace())) {
            val q = input.substring(lastAt + 1)
            if (!q.contains(' ')) {
                showAtPicker = true
                atQuery = q
                atFiles = projectRoot?.let {
                    ecosystem.findProjectFiles(it, q, rgBinary, limit = 20)
                }.orEmpty()
            } else showAtPicker = false
        } else showAtPicker = false
    }

    val matchingSlash = remember(input, callbacks.slashCommands) {
        if (input.startsWith("/") && !input.contains(' ')) {
            val q = input.removePrefix("/").lowercase()
            callbacks.slashCommands.filter { it.name.lowercase().startsWith(q) }.take(8)
        } else emptyList()
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Context usage + Thinking + Live TUI shortcut bar
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = if (callbacks.activeEngineLoaded) JarvisColors.Emerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = callbacks.activeEngineLabel,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .weight(1f)
                            .clickable { callbacks.onLoadOrOffloadEngine() },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { showThinkingMenu = !showThinkingMenu }
                    ) {
                        Text(
                            text = "Think: ${callbacks.thinkingLevel}",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { callbacks.onOpenLivePiTui() }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(Icons.Rounded.Terminal, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp))
                            Text("TUI", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                val maxCtx = callbacks.contextMax.coerceAtLeast(1)
                val ratio = (callbacks.contextUsed.toFloat() / maxCtx.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { ratio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(99.dp)),
                    color = when {
                        ratio > 0.85f -> JarvisColors.Red
                        ratio > 0.65f -> JarvisColors.Amber
                        else -> MaterialTheme.colorScheme.primary
                    }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (callbacks.isCompacting) "Compacting context…"
                        else "${callbacks.sessionName.ifBlank { "Pi v1.11.0 RPC" }} · ${callbacks.contextUsed}/$maxCtx ctx",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "/compact  /tree  /new",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { callbacks.onRunSlashCommand("/compact") }
                    )
                }

                AnimatedVisibility(visible = showThinkingMenu) {
                    Row(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("off", "minimal", "low", "medium", "high").forEach { lvl ->
                            FilterChip(
                                selected = callbacks.thinkingLevel == lvl,
                                onClick = {
                                    callbacks.onSetThinkingLevel(lvl)
                                    showThinkingMenu = false
                                },
                                label = { Text(lvl, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            }
        }

        // Actionable Engine Error Card (Retry / Fallback 4096 / Copy Diagnostics)
        if (!callbacks.engineError.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            EngineDiagnosticErrorCard(
                errorMessage = callbacks.engineError,
                logs = callbacks.engineErrorLogs,
                onRetry = callbacks.onRetryEngine,
                onFallback4096 = callbacks.onFallback4096,
                onCopy = {
                    val clip = context.getSystemService(android.content.ClipboardManager::class.java)
                    val text = buildString {
                        appendLine("Jarvis Engine Error: ${callbacks.engineError}")
                        callbacks.engineErrorLogs.forEach { appendLine(it) }
                    }
                    clip?.setPrimaryClip(android.content.ClipData.newPlainText("Jarvis Diagnostics", text))
                }
            )
        }

        Spacer(Modifier.height(6.dp))

        // Real Pi RPC conversation + streaming tool cards
        if (callbacks.turns.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 24.dp)
                ) {
                    Icon(
                        Icons.Rounded.Code,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(34.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Official Pi Coding Agent v1.11.0",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Real RPC mode with read, write, edit, bash, web_search & persistent JSONL sessions.\nType / for slash commands or @ to attach project files.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = callbacks.onOpenModelStore) {
                            Text("Models")
                        }
                        Button(onClick = callbacks.onOpenLivePiTui) {
                            Icon(Icons.Rounded.Terminal, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Launch Live Pi TUI")
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 4.dp)
            ) {
                items(callbacks.turns, key = { it.id }) { turn ->
                    PiTurnBubble(turn = turn)
                }
            }
        }

        // Live stage status bar while loading or running
        if (!callbacks.statusNote.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Text(
                        text = callbacks.statusNote,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Slash command `/` autocomplete popup
        if (matchingSlash.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 190.dp)
                    .padding(bottom = 4.dp)
            ) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    matchingSlash.forEach { cmd ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    input = ""
                                    callbacks.onRunSlashCommand("/${cmd.name}")
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "/${cmd.name}",
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = cmd.description,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        // `@file` fuzzy context picker (backed by bundled ripgrep)
        if (showAtPicker && atFiles.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 160.dp)
                    .padding(bottom = 4.dp)
            ) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    atFiles.forEach { rel ->
                        Text(
                            text = "@$rel",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val idx = input.lastIndexOf('@')
                                    input = if (idx >= 0) input.substring(0, idx) + "@$rel " else "@$rel "
                                    showAtPicker = false
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Composer with mid-turn Steer / Queue Follow-up / Stop (Esc)
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = {
                        Text(
                            text = if (callbacks.isRunning) "Steer or queue follow-up…" else "Message Pi (try /tree or @file)…",
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TextButton(
                        onClick = { input = "/" },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) { Text("/", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold) }
                    TextButton(
                        onClick = { input += if (input.isEmpty() || input.last().isWhitespace()) "@" else " @" },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) { Text("@file", style = MaterialTheme.typography.labelSmall) }
                    Spacer(Modifier.weight(1f))
                    if (callbacks.isRunning) {
                        if (input.isNotBlank()) {
                            OutlinedButton(
                                onClick = {
                                    val msg = input.trim()
                                    input = ""
                                    callbacks.onSteer(msg)
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) { Text("Steer", style = MaterialTheme.typography.labelSmall) }
                            OutlinedButton(
                                onClick = {
                                    val msg = input.trim()
                                    input = ""
                                    callbacks.onFollowUp(msg)
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Rounded.Queue, null, modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("Queue", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Button(
                            onClick = callbacks.onAbort,
                            colors = ButtonDefaults.buttonColors(containerColor = JarvisColors.Red),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.Rounded.Stop, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("Esc", style = MaterialTheme.typography.labelSmall)
                        }
                    } else {
                        Button(
                            onClick = {
                                val msg = input.trim()
                                if (msg.isNotEmpty()) {
                                    input = ""
                                    if (msg.startsWith("/")) callbacks.onRunSlashCommand(msg)
                                    else callbacks.onSendPrompt(msg)
                                }
                            },
                            enabled = input.isNotBlank(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Send", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PiTurnBubble(turn: PiChatTurn) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (turn.isUser) Alignment.End else Alignment.Start
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (turn.isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
            border = if (turn.isUser) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(if (turn.isUser) 0.88f else 1f)
        ) {
            Column(modifier = Modifier.padding(11.dp)) {
                if (!turn.isUser && turn.thinkingText.isNotBlank()) {
                    var expanded by remember { mutableStateOf(false) }
                    Text(
                        text = if (expanded) "Hide thinking ▾" else "Thinking (${turn.thinkingText.length} chars) ▸",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { expanded = !expanded }
                    )
                    if (expanded) {
                        Text(
                            text = turn.thinkingText,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp, bottom = 6.dp)
                        )
                    }
                }

                if (turn.steps.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                        turn.steps.forEach { step ->
                            PiRichToolCard(step)
                        }
                    }
                }

                if (turn.text.isNotBlank()) {
                    Text(
                        text = turn.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (turn.isUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                    )
                } else if (turn.isStreaming) {
                    Text(
                        text = "…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (turn.contextNote.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = turn.contextNote,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = if (turn.isUser) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.75f)
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun PiRichToolCard(step: WorkspaceStep) {
    var expanded by remember { mutableStateOf(!step.diffText.isNullOrBlank()) }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = when (step.status) {
                        WorkspaceStepStatus.RUNNING -> Icons.Rounded.Build
                        WorkspaceStepStatus.SUCCEEDED -> Icons.Rounded.CheckCircle
                        WorkspaceStepStatus.ERROR -> Icons.Rounded.ErrorOutline
                    },
                    contentDescription = null,
                    tint = when (step.status) {
                        WorkspaceStepStatus.RUNNING -> JarvisColors.Amber
                        WorkspaceStepStatus.SUCCEEDED -> JarvisColors.Emerald
                        WorkspaceStepStatus.ERROR -> JarvisColors.Red
                    },
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = step.title,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                step.durationMs?.let {
                    Text(
                        text = "${it}ms",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 6.dp)) {
                    if (!step.diffText.isNullOrBlank()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF0D1117))
                                .padding(6.dp)
                                .horizontalScroll(rememberScrollState())
                        ) {
                            step.diffText.lines().forEach { dl ->
                                val col = when {
                                    dl.startsWith("+") && !dl.startsWith("+++") -> Color(0xFF3FB950)
                                    dl.startsWith("-") && !dl.startsWith("---") -> Color(0xFFF85149)
                                    dl.startsWith("@@") -> Color(0xFF79C0FF)
                                    else -> Color(0xFFC9D1D9)
                                }
                                Text(
                                    text = dl,
                                    color = col,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    lineHeight = 13.sp
                                )
                            }
                        }
                    } else if (step.detailText.isNotBlank()) {
                        Text(
                            text = step.detailText.take(1200),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            lineHeight = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else if (step.argsSummary.isNotBlank()) {
                        Text(
                            text = step.argsSummary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun EngineDiagnosticErrorCard(
    errorMessage: String,
    logs: List<String>,
    onRetry: () -> Unit,
    onFallback4096: () -> Unit,
    onCopy: () -> Unit
) {
    var showLogs by remember { mutableStateOf(true) }
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = JarvisColors.Red.copy(alpha = 0.12f)),
        border = BorderStroke(1.dp, JarvisColors.Red.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.ErrorOutline, null, tint = JarvisColors.Red, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
            }
            if (logs.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (showLogs) "Hide stderr tail (${logs.size} lines) ▾" else "Show stderr tail ▸",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { showLogs = !showLogs }
                )
                if (showLogs) {
                    Text(
                        text = logs.takeLast(25).joinToString("\n"),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 9.5.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .heightIn(max = 120.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF0D1117).copy(alpha = 0.85f))
                            .padding(6.dp)
                            .verticalScroll(rememberScrollState())
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRetry, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                    Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Retry", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(onClick = onFallback4096, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                    Text("Fallback 4096 ctx", style = MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = onCopy, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.ContentCopy, "Copy Diagnostics", modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

/**
 * Interactive Session Branch Tree (`/tree` & `/sessions` & `/export`) + Tool Timeline.
 */
@Composable
fun PiSessionTreeAndStepsTab(
    projectRoot: File?,
    ecosystem: PiEcosystemManager,
    piClient: PiRpcClient?,
    steps: List<WorkspaceStep>,
    onForkEntry: (String) -> Unit,
    onSwitchSession: (String) -> Unit,
    onExportHtml: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var treeNodes by remember { mutableStateOf<List<PiTreeNodeUi>>(emptyList()) }
    var sessions by remember { mutableStateOf<List<PiSessionSummary>>(emptyList()) }
    var refreshNote by remember { mutableStateOf("") }

    fun refreshAll() {
        sessions = projectRoot?.let { ecosystem.listSessions(it) }.orEmpty()
        if (piClient?.isAlive == true) {
            scope.launch {
                val res = piClient.getTree()
                val raw = res.getOrNull()?.data?.toString().orEmpty()
                if (raw.isNotBlank()) {
                    treeNodes = parseTreeNodesFromJson(raw)
                }
                refreshNote = if (res.isSuccess) "Synced live Pi tree" else "Read local sessions"
            }
        } else {
            treeNodes = sessions.firstOrNull()?.let { parseTreeNodesFromSessionFile(File(it.path)) }.orEmpty()
        }
    }

    LaunchedEffect(projectRoot) { refreshAll() }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 4.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = { refreshAll() }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                    Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Refresh Tree", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(onClick = onExportHtml, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                    Icon(Icons.Rounded.Share, null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Export HTML", style = MaterialTheme.typography.labelSmall)
                }
                if (refreshNote.isNotBlank()) {
                    Text(refreshNote, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        item {
            Text(
                "Session Branch Tree (/tree)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (treeNodes.isEmpty()) {
            item {
                Text(
                    "No session branches recorded yet. Send a prompt in Pi Agent to build the JSONL branch tree.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(treeNodes, key = { it.id }) { node ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = (node.depth.coerceAtMost(4) * 14).dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.CallSplit, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(node.role.uppercase(), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                            Text(node.preview, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = { onForkEntry(node.id) }) {
                            Text("Fork", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(6.dp))
            Text(
                "Saved Sessions (/resume)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (sessions.isEmpty()) {
            item {
                Text("No saved JSONL sessions in this project yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            items(sessions, key = { it.path }) { sess ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSwitchSession(sess.path) }
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(sess.name, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            Text("${sess.entryCount} entries · ${sess.sizeBytes / 1024} KB", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("Resume", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        if (steps.isNotEmpty()) {
            item {
                Spacer(Modifier.height(6.dp))
                Text("Recent Tool Steps (${steps.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            items(steps.reversed(), key = { it.id }) { step ->
                PiRichToolCard(step)
            }
        }
    }
}

/**
 * Built-in Pi Ecosystem Manager Drawer (`AGENTS.md`, `SYSTEM.md`, Skills, Extensions, Prompt Templates, /reload).
 */
@Composable
fun PiConfigTabContent(
    projectRoot: File?,
    ecosystem: PiEcosystemManager,
    onReloadEcosystem: () -> Unit,
    modifier: Modifier = Modifier
) {
    var subTab by remember { mutableStateOf("AGENTS") }
    var docContent by remember { mutableStateOf("") }
    var targetFile by remember { mutableStateOf<File?>(null) }
    var saveBanner by remember { mutableStateOf("") }
    var skills by remember { mutableStateOf<List<PiSkillItem>>(emptyList()) }
    var extensions by remember { mutableStateOf<List<PiExtensionItem>>(emptyList()) }
    var prompts by remember { mutableStateOf<List<PiPromptTemplateItem>>(emptyList()) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newBody by remember { mutableStateOf("") }

    fun loadData() {
        ecosystem.ensureDirs()
        skills = ecosystem.listSkills(projectRoot)
        extensions = ecosystem.listExtensions()
        prompts = ecosystem.listPromptTemplates()
        when (subTab) {
            "AGENTS" -> {
                val f = projectRoot?.let { ecosystem.projectAgentsFile(it) } ?: ecosystem.globalAgentsFile
                targetFile = f
                docContent = ecosystem.readFileText(f)
            }
            "SYSTEM" -> {
                val f = ecosystem.globalSystemFile
                targetFile = f
                docContent = ecosystem.readFileText(f)
            }
            "MODELS" -> {
                val f = ecosystem.modelsJsonFile
                targetFile = f
                docContent = ecosystem.readFileText(f)
            }
        }
    }

    LaunchedEffect(subTab, projectRoot) { loadData() }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("AGENTS", "SYSTEM", "SKILLS", "EXTENSIONS", "PROMPTS", "MODELS").forEach { tab ->
                FilterChip(
                    selected = subTab == tab,
                    onClick = { subTab = tab; saveBanner = "" },
                    label = { Text(tab, style = MaterialTheme.typography.labelSmall) }
                )
            }
            OutlinedButton(
                onClick = {
                    onReloadEcosystem()
                    saveBanner = "Triggered Pi /reload"
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("/reload", style = MaterialTheme.typography.labelSmall)
            }
        }

        if (saveBanner.isNotBlank()) {
            Text(
                saveBanner,
                style = MaterialTheme.typography.labelSmall,
                color = JarvisColors.Emerald,
                modifier = Modifier.padding(vertical = 4.dp)
            )
        }

        Spacer(Modifier.height(6.dp))

        when (subTab) {
            "AGENTS", "SYSTEM", "MODELS" -> {
                Text(
                    text = targetFile?.absolutePath ?: "",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 10.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = docContent,
                    onValueChange = { docContent = it },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = {
                        val f = targetFile ?: return@Button
                        ecosystem.writeFileText(f, docContent).onSuccess {
                            saveBanner = "Saved ${f.name}"
                        }.onFailure {
                            saveBanner = "Error: ${it.message}"
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Save, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save ${targetFile?.name ?: "File"}")
                }
            }
            "SKILLS" -> {
                Button(onClick = { newName = ""; newBody = "---\nname: my-skill\ndescription: Describe when Pi should use this skill\n---\n\n"; showCreateDialog = true }) {
                    Icon(Icons.Rounded.Add, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New SKILL.md")
                }
                Spacer(Modifier.height(6.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(skills, key = { it.id }) { sk ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${sk.name} (${sk.scope})", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                    Text(sk.preview.ifBlank { "SKILL.md" }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                                Switch(checked = sk.enabled, onCheckedChange = {
                                    ecosystem.toggleSkill(sk, it)
                                    loadData()
                                })
                                IconButton(onClick = { ecosystem.deleteSkill(sk); loadData() }) {
                                    Icon(Icons.Rounded.Delete, "Delete", tint = JarvisColors.Red, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
            "EXTENSIONS" -> {
                Button(onClick = {
                    newName = "custom-ext.mjs"
                    newBody = "export default function (pi) {\n  // Register custom tools or slash commands\n}\n"
                    showCreateDialog = true
                }) {
                    Icon(Icons.Rounded.Extension, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New Extension (.mjs)")
                }
                Spacer(Modifier.height(6.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(extensions, key = { it.id }) { ext ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${ext.name}${if (ext.isBundled) " (Bundled)" else ""}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(ext.file.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(
                                    checked = ext.enabled,
                                    enabled = !ext.isBundled,
                                    onCheckedChange = {
                                        ecosystem.toggleCustomExtension(ext, it)
                                        loadData()
                                    }
                                )
                            }
                        }
                    }
                }
            }
            "PROMPTS" -> {
                Button(onClick = {
                    newName = "review"
                    newBody = "Review the changed files in this project for bugs, security risks, and performance issues."
                    showCreateDialog = true
                }) {
                    Icon(Icons.Rounded.Description, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New Prompt Template")
                }
                Spacer(Modifier.height(6.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(prompts, key = { it.name }) { p ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("/${p.name}", style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.primary)
                                    Text(p.content.take(90), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                                }
                                IconButton(onClick = { ecosystem.deletePromptTemplate(p); loadData() }) {
                                    Icon(Icons.Rounded.Delete, "Delete", tint = JarvisColors.Red, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("Create $subTab Entry") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Name") }, singleLine = true)
                    OutlinedTextField(value = newBody, onValueChange = { newBody = it }, label = { Text("Content") }, minLines = 5, maxLines = 10)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    when (subTab) {
                        "SKILLS" -> ecosystem.createOrUpdateSkill(newName, newBody)
                        "EXTENSIONS" -> ecosystem.saveCustomExtension(newName, newBody)
                        "PROMPTS" -> ecosystem.savePromptTemplate(newName, newBody)
                    }
                    showCreateDialog = false
                    loadData()
                    saveBanner = "Created $newName — tap /reload to apply"
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text("Cancel") }
            }
        )
    }
}

private fun parseTreeNodesFromJson(raw: String): List<PiTreeNodeUi> {
    val out = mutableListOf<PiTreeNodeUi>()
    val entryRegex = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"[^{}]*?\"role\"\\s*:\\s*\"([^\"]+)\"")
    entryRegex.findAll(raw).take(60).forEachIndexed { idx, m ->
        val id = m.groupValues[1]
        val role = m.groupValues[2]
        out += PiTreeNodeUi(id = id, parentId = null, role = role, preview = "Node ${id.take(10)}", depth = if (idx == 0) 0 else 1)
    }
    return out
}

private fun parseTreeNodesFromSessionFile(file: File): List<PiTreeNodeUi> {
    if (!file.exists()) return emptyList()
    val out = mutableListOf<PiTreeNodeUi>()
    runCatching {
        file.useLines { lines ->
            for (line in lines) {
                val id = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(line)?.groupValues?.getOrNull(1) ?: continue
                val role = Regex("\"role\"\\s*:\\s*\"([^\"]+)\"").find(line)?.groupValues?.getOrNull(1)
                    ?: Regex("\"type\"\\s*:\\s*\"([^\"]+)\"").find(line)?.groupValues?.getOrNull(1)
                    ?: "entry"
                val preview = Regex("\"text\"\\s*:\\s*\"([^\"]{1,100})").find(line)?.groupValues?.getOrNull(1)
                    ?: role
                out += PiTreeNodeUi(id = id, parentId = null, role = role, preview = preview, depth = if (out.isEmpty()) 0 else 1)
                if (out.size >= 50) break
            }
        }
    }
    return out
}
