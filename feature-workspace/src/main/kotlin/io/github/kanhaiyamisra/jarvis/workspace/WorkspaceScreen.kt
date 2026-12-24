package io.github.kanhaiyamisra.jarvis.workspace

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import java.io.File
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.kanhaiyamisra.jarvis.common.theme.JarvisColors

/**
 * Full Authentic Official Pi Coding Agent v1.11.0 IDE Workspace:
 * `Pi Agent | Files | Tree | Live Pi | Config`
 */
@Composable
fun WorkspaceScreen(
    projectManager: ProjectManager,
    terminalManager: TerminalSessionManager,
    piClient: PiRpcClient? = null,
    ecosystem: PiEcosystemManager? = null,
    rgBinary: File? = null,
    piCallbacks: PiWorkspaceCallbacks = PiWorkspaceCallbacks(),
    externalSteps: List<WorkspaceStep> = emptyList(),
    initialProjectId: String = ProjectManager.DEFAULT_PROJECT_ID,
    initialTab: WorkspaceTab = WorkspaceTab.PI_AGENT,
    onProjectChanged: ((String) -> Unit)? = null,
    onOpenChat: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    onSafUriSelected: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var selectedTab by remember(initialTab) { mutableStateOf(initialTab) }
    var projects by remember { mutableStateOf<List<ProjectSummary>>(emptyList()) }
    var activeProject by remember { mutableStateOf<ProjectSummary?>(null) }
    var fileTree by remember { mutableStateOf<List<ProjectFileNode>>(emptyList()) }
    var selectedFilePath by remember { mutableStateOf<String?>(null) }
    var viewingFilePath by remember { mutableStateOf<String?>(null) }
    var viewingFileContent by remember { mutableStateOf("") }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var showNewFileDialog by remember { mutableStateOf(false) }
    var showNewProjectDialog by remember { mutableStateOf(false) }
    var showProjectMenu by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }

    val resolvedEcosystem = remember(ecosystem, context) {
        ecosystem ?: PiEcosystemManager(
            agentDir = File(context.filesDir, "pi-agent-home"),
            extensionsDir = File(context.filesDir, "pi-agent/extensions")
        )
    }

    val piStepsState = piClient?.steps?.collectAsStateWithLifecycle()
    val steps = if (piStepsState != null && piStepsState.value.isNotEmpty()) {
        piStepsState.value
    } else {
        externalSteps
    }
    val terminalLines by terminalManager.lines.collectAsStateWithLifecycle()
    val terminalRunning by terminalManager.isRunning.collectAsStateWithLifecycle()
    val terminalPtyMode by terminalManager.isPtyMode.collectAsStateWithLifecycle()

    fun refreshWorkspace(targetId: String? = activeProject?.id) {
        val starter = projectManager.ensureStarterProject()
        val list = projectManager.listProjects()
        projects = list
        val chosen = list.firstOrNull { it.id == targetId } ?: starter
        activeProject = chosen
        fileTree = projectManager.listFileTree(chosen.id)
        if (selectedFilePath == null && fileTree.isNotEmpty()) {
            selectedFilePath = firstFilePath(fileTree)
        }
    }

    LaunchedEffect(initialProjectId) {
        refreshWorkspace(initialProjectId)
    }

    val safImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null && activeProject != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            onSafUriSelected?.invoke(uri.toString())
            val result = projectManager.importFromSafTree(context, uri, activeProject!!.id)
            statusBanner = result.fold(
                onSuccess = { count -> "Imported $count files from folder." },
                onFailure = { err -> "Import failed: ${err.message}" }
            )
            refreshWorkspace(activeProject!!.id)
        }
    }

    val safExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null && activeProject != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            onSafUriSelected?.invoke(uri.toString())
            val result = projectManager.exportToSafTree(context, activeProject!!.id, uri)
            statusBanner = result.fold(
                onSuccess = { count -> "Exported $count files to folder." },
                onFailure = { err -> "Export failed: ${err.message}" }
            )
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
            .imePadding()
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        // --- Header Bar ---
        WorkspaceHeaderBar(
            activeProject = activeProject,
            projects = projects,
            showProjectMenu = showProjectMenu,
            onToggleProjectMenu = { showProjectMenu = !showProjectMenu },
            onDismissProjectMenu = { showProjectMenu = false },
            onSelectProject = { proj ->
                showProjectMenu = false
                selectedFilePath = null
                refreshWorkspace(proj.id)
                onProjectChanged?.invoke(proj.id)
                terminalManager.start(projectManager.projectDir(proj.id))
            },
            onCreateProjectClick = {
                showProjectMenu = false
                showNewProjectDialog = true
            },
            showOverflowMenu = showOverflowMenu,
            onToggleOverflowMenu = { showOverflowMenu = !showOverflowMenu },
            onDismissOverflowMenu = { showOverflowMenu = false },
            onNewFileClick = {
                showOverflowMenu = false
                showNewFileDialog = true
            },
            onImportSafClick = {
                showOverflowMenu = false
                safImportLauncher.launch(null)
            },
            onExportSafClick = {
                showOverflowMenu = false
                safExportLauncher.launch(null)
            },
            onRunClick = {
                selectedTab = WorkspaceTab.TERMINAL
                val project = activeProject
                if (project != null && !terminalRunning) {
                    terminalManager.start(projectManager.projectDir(project.id))
                }
                terminalManager.sendCommand("ls -la")
            },
            onBack = onBack ?: onOpenChat
        )

        Spacer(modifier = Modifier.height(8.dp))

        // --- Authentic Pi IDE Segmented Tab Bar ---
        WorkspaceSegmentedTabs(
            selectedTab = selectedTab,
            stepCount = steps.size,
            terminalRunning = terminalRunning,
            onOpenChat = null,
            onSelectTab = { tab ->
                selectedTab = tab
                if (tab == WorkspaceTab.TERMINAL && !terminalRunning) {
                    activeProject?.let { proj ->
                        terminalManager.start(projectManager.projectDir(proj.id))
                    }
                }
            }
        )

        AnimatedVisibility(visible = statusBanner != null) {
            statusBanner?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { statusBanner = null },
                            modifier = Modifier.size(20.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        val activeRootDir = activeProject?.let { projectManager.projectDir(it.id) }

        // --- Active Tab Body ---
        Box(modifier = Modifier.weight(1f)) {
            when (selectedTab) {
                WorkspaceTab.PI_AGENT -> PiAgentTabContent(
                    projectRoot = activeRootDir,
                    ecosystem = resolvedEcosystem,
                    rgBinary = rgBinary,
                    callbacks = piCallbacks.copy(
                        onOpenLivePiTui = {
                            selectedTab = WorkspaceTab.TERMINAL
                            activeRootDir?.let { terminalManager.launchLivePiTui(it) }
                        }
                    )
                )

                WorkspaceTab.FILES -> FilesTabContent(
                    fileTree = fileTree,
                    selectedFilePath = selectedFilePath,
                    steps = steps,
                    terminalLines = terminalLines,
                    terminalRunning = terminalRunning,
                    onSelectFile = { path ->
                        selectedFilePath = path
                        val projId = activeProject?.id ?: return@FilesTabContent
                        runCatching { projectManager.readFile(projId, path) }
                            .onSuccess { text ->
                                viewingFilePath = path
                                viewingFileContent = text
                            }
                            .onFailure { err ->
                                statusBanner = "Could not open $path: ${err.message}"
                            }
                    },
                    onNewFileClick = { showNewFileDialog = true },
                    onOpenSteps = { selectedTab = WorkspaceTab.TREE_STEPS },
                    onOpenTerminal = { selectedTab = WorkspaceTab.TERMINAL }
                )

                WorkspaceTab.TREE_STEPS -> PiSessionTreeAndStepsTab(
                    projectRoot = activeRootDir,
                    ecosystem = resolvedEcosystem,
                    piClient = piClient,
                    steps = steps,
                    onForkEntry = piCallbacks.onForkFromEntry,
                    onSwitchSession = piCallbacks.onSwitchSession,
                    onExportHtml = piCallbacks.onExportHtml
                )

                WorkspaceTab.TERMINAL -> TerminalTabContent(
                    lines = terminalLines,
                    isRunning = terminalRunning,
                    isPtyMode = terminalPtyMode,
                    onLaunchPiTui = {
                        activeRootDir?.let { terminalManager.launchLivePiTui(it) }
                    },
                    onSendCommand = { cmd -> terminalManager.sendCommand(cmd) },
                    onInterrupt = { terminalManager.sendInterrupt() },
                    onSendRaw = { raw -> terminalManager.sendRawInput(raw) },
                    onPreviousHistory = { terminalManager.previousHistory() },
                    onNextHistory = { terminalManager.nextHistory() },
                    onClear = { terminalManager.clear() },
                    onRestart = {
                        activeProject?.let { proj ->
                            terminalManager.start(projectManager.projectDir(proj.id))
                        }
                    }
                )

                WorkspaceTab.CONFIG -> PiConfigTabContent(
                    projectRoot = activeRootDir,
                    ecosystem = resolvedEcosystem,
                    onReloadEcosystem = piCallbacks.onReloadEcosystem
                )
            }
        }
    }

    // --- Code Viewer / Editor Modal ---
    if (viewingFilePath != null && activeProject != null) {
        val currentPath = viewingFilePath!!
        CodeViewerDialog(
            filePath = currentPath,
            initialContent = viewingFileContent,
            onDismiss = { viewingFilePath = null },
            onSave = { updated ->
                val diff = projectManager.writeFile(activeProject!!.id, currentPath, updated)
                viewingFileContent = updated
                refreshWorkspace(activeProject!!.id)
                statusBanner = if (diff.hasChanges) {
                    "Saved $currentPath (+${diff.addedCount} / -${diff.removedCount} lines)"
                } else {
                    "Saved $currentPath (no changes)"
                }
            },
            onDelete = {
                projectManager.deleteEntry(activeProject!!.id, currentPath)
                if (selectedFilePath == currentPath) selectedFilePath = null
                viewingFilePath = null
                refreshWorkspace(activeProject!!.id)
                statusBanner = "Deleted $currentPath"
            }
        )
    }

    // --- New File / Folder Dialog ---
    if (showNewFileDialog && activeProject != null) {
        NewEntryDialog(
            onDismiss = { showNewFileDialog = false },
            onCreate = { relativePath, isFolder ->
                runCatching {
                    if (isFolder) {
                        projectManager.createDirectory(activeProject!!.id, relativePath)
                        statusBanner = "Created folder $relativePath"
                    } else {
                        projectManager.createFile(activeProject!!.id, relativePath, "")
                        selectedFilePath = relativePath
                        statusBanner = "Created $relativePath"
                    }
                    refreshWorkspace(activeProject!!.id)
                }.onFailure { err ->
                    statusBanner = "Create failed: ${err.message}"
                }
                showNewFileDialog = false
            }
        )
    }

    // --- New Project Dialog ---
    if (showNewProjectDialog) {
        NewProjectDialog(
            onDismiss = { showNewProjectDialog = false },
            onCreate = { name ->
                val created = projectManager.createProject(name, seedStarter = false)
                showNewProjectDialog = false
                selectedFilePath = null
                refreshWorkspace(created.id)
                onProjectChanged?.invoke(created.id)
                terminalManager.start(projectManager.projectDir(created.id))
                statusBanner = "Switched to ${created.name}"
            }
        )
    }
}

@Composable
private fun WorkspaceHeaderBar(
    activeProject: ProjectSummary?,
    projects: List<ProjectSummary>,
    showProjectMenu: Boolean,
    onToggleProjectMenu: () -> Unit,
    onDismissProjectMenu: () -> Unit,
    onSelectProject: (ProjectSummary) -> Unit,
    onCreateProjectClick: () -> Unit,
    showOverflowMenu: Boolean,
    onToggleOverflowMenu: () -> Unit,
    onDismissOverflowMenu: () -> Unit,
    onNewFileClick: () -> Unit,
    onImportSafClick: () -> Unit,
    onExportSafClick: () -> Unit,
    onRunClick: () -> Unit,
    onBack: (() -> Unit)?
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.width(2.dp))
        }

        Box(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onToggleProjectMenu)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = activeProject?.name ?: "Workspace",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AccountTree,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "active",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            }

            DropdownMenu(
                expanded = showProjectMenu,
                onDismissRequest = onDismissProjectMenu
            ) {
                projects.forEach { proj ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(proj.name, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${proj.fileCount} files",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        leadingIcon = {
                            Icon(Icons.Rounded.Folder, contentDescription = null)
                        },
                        onClick = { onSelectProject(proj) }
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("New project…") },
                    leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, contentDescription = null) },
                    onClick = onCreateProjectClick
                )
            }
        }

        IconButton(onClick = onNewFileClick, modifier = Modifier.size(36.dp)) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = "New File",
                tint = MaterialTheme.colorScheme.onSurface
            )
        }

        Box {
            IconButton(onClick = onToggleOverflowMenu, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "Project Actions",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DropdownMenu(
                expanded = showOverflowMenu,
                onDismissRequest = onDismissOverflowMenu
            ) {
                DropdownMenuItem(
                    text = { Text("New file or folder") },
                    leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    onClick = onNewFileClick
                )
                DropdownMenuItem(
                    text = { Text("Import folder (SAF)") },
                    leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                    onClick = onImportSafClick
                )
                DropdownMenuItem(
                    text = { Text("Export folder (SAF)") },
                    leadingIcon = { Icon(Icons.Rounded.Upload, contentDescription = null) },
                    onClick = onExportSafClick
                )
            }
        }

        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onRunClick)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayCircleOutline,
                contentDescription = "Run",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = "Run",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun WorkspaceSegmentedTabs(
    selectedTab: WorkspaceTab,
    stepCount: Int,
    terminalRunning: Boolean,
    onOpenChat: (() -> Unit)?,
    onSelectTab: (WorkspaceTab) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onOpenChat != null) {
                TabPill(
                    label = "Chat",
                    selected = false,
                    showDot = false,
                    dotColor = JarvisColors.TealDark,
                    onClick = onOpenChat
                )
            }
            WorkspaceTab.entries.forEach { tab ->
                val badge = if (tab == WorkspaceTab.TREE_STEPS && stepCount > 0) " ($stepCount)" else ""
                val showDot = (tab == WorkspaceTab.PI_AGENT && selectedTab == tab) ||
                    (tab == WorkspaceTab.TERMINAL && terminalRunning)
                val dotColor = if (tab == WorkspaceTab.TERMINAL) {
                    JarvisColors.Emerald
                } else {
                    Color.White.copy(alpha = 0.85f)
                }
                TabPill(
                    label = "${tab.label}$badge",
                    selected = selectedTab == tab,
                    showDot = showDot,
                    dotColor = dotColor,
                    onClick = { onSelectTab(tab) }
                )
            }
        }
    }
}

@Composable
private fun TabPill(
    label: String,
    selected: Boolean,
    showDot: Boolean,
    dotColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (showDot) {
            Spacer(modifier = Modifier.width(5.dp))
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
        }
    }
}

@Composable
private fun FilesTabContent(
    fileTree: List<ProjectFileNode>,
    selectedFilePath: String?,
    steps: List<WorkspaceStep>,
    terminalLines: List<TerminalLine>,
    terminalRunning: Boolean,
    onSelectFile: (String) -> Unit,
    onNewFileClick: () -> Unit,
    onOpenSteps: () -> Unit,
    onOpenTerminal: () -> Unit
) {
    var filesExpanded by remember { mutableStateOf(true) }
    val expandedFolders = remember { mutableStateMapOf<String, Boolean>("src" to true) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        // --- Project Files Card ---
        item(key = "project-files-card") {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { filesExpanded = !filesExpanded },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Project Files",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onNewFileClick,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Text("New File", style = MaterialTheme.typography.labelMedium)
                        }
                        Icon(
                            imageVector = if (filesExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    AnimatedVisibility(visible = filesExpanded) {
                        Column(modifier = Modifier.padding(top = 8.dp)) {
                            if (fileTree.isEmpty()) {
                                Text(
                                    text = "No files yet. Tap + New File or import a folder via SAF.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp)
                                )
                            } else {
                                FileTreeNodes(
                                    nodes = fileTree,
                                    depth = 0,
                                    selectedFilePath = selectedFilePath,
                                    expandedFolders = expandedFolders,
                                    onToggleFolder = { rel ->
                                        expandedFolders[rel] = !(expandedFolders[rel] ?: false)
                                    },
                                    onSelectFile = onSelectFile
                                )
                            }
                        }
                    }
                }
            }
        }

        // --- Compact Agent Steps & Diff Preview Card (matches mockup) ---
        item(key = "steps-preview-card") {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenSteps)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.SmartToy,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Agent Steps & Diff",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = if (steps.isEmpty()) "0 steps" else "${steps.size} steps",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (steps.isEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Pi tool calls and unified diffs appear here during coding tasks.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Spacer(modifier = Modifier.height(10.dp))
                        steps.takeLast(3).forEachIndexed { idx, step ->
                            StepTimelineRow(
                                step = step,
                                isLast = idx == steps.takeLast(3).lastIndex,
                                expanded = idx == steps.takeLast(3).lastIndex && step.diffText != null,
                                onToggleExpand = onOpenSteps
                            )
                        }
                    }
                }
            }
        }

        // --- Compact Quick Terminal Peek Card (matches mockup) ---
        item(key = "quick-terminal-card") {
            Surface(
                color = Color(0xFF0D1117),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenTerminal)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Terminal,
                            contentDescription = null,
                            tint = Color(0xFF9CA3AF),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Quick Terminal",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color(0xFFF3F4F6),
                            modifier = Modifier.weight(1f)
                        )
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (terminalRunning) JarvisColors.Emerald else Color(0xFF6B7280))
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    val previewLine = terminalLines.lastOrNull()?.text ?: "$ Tap to open interactive BusyBox shell"
                    Text(
                        text = previewLine,
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = if (terminalRunning) Color(0xFF34D399) else Color(0xFF9CA3AF)
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun FileTreeNodes(
    nodes: List<ProjectFileNode>,
    depth: Int,
    selectedFilePath: String?,
    expandedFolders: Map<String, Boolean>,
    onToggleFolder: (String) -> Unit,
    onSelectFile: (String) -> Unit
) {
    for (node in nodes) {
        val indent = (depth * 18).dp
        if (node.isDirectory) {
            val isExpanded = expandedFolders[node.relativePath] ?: false
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onToggleFolder(node.relativePath) }
                    .padding(start = indent, top = 7.dp, bottom = 7.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (isExpanded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = if (isExpanded) Icons.Rounded.FolderOpen else Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = node.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isExpanded) {
                FileTreeNodes(
                    nodes = node.children,
                    depth = depth + 1,
                    selectedFilePath = selectedFilePath,
                    expandedFolders = expandedFolders,
                    onToggleFolder = onToggleFolder,
                    onSelectFile = onSelectFile
                )
            }
        } else {
            val isSelected = node.relativePath == selectedFilePath
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent
                    )
                    .clickable { onSelectFile(node.relativePath) }
                    .padding(start = indent + 12.dp, top = 8.dp, bottom = 8.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isSelected) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                FileExtensionBadge(extension = node.extension)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = node.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${node.lineCount} lines",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun FileExtensionBadge(extension: String) {
    val (label, bg, fg) = when (extension.lowercase()) {
        "js", "mjs", "cjs" -> Triple("JS", Color(0xFFFACC15), Color(0xFF1F2937))
        "ts", "tsx" -> Triple("TS", Color(0xFF3B82F6), Color.White)
        "css", "scss" -> Triple("CSS", Color(0xFF0EA5E9), Color.White)
        "html", "htm" -> Triple("5", Color(0xFFF97316), Color.White)
        "json" -> Triple("{}", Color(0xFFEAB308).copy(alpha = 0.22f), Color(0xFFFDE047))
        "kt", "kts" -> Triple("KT", Color(0xFF8B5CF6), Color.White)
        "py" -> Triple("PY", Color(0xFF10B981), Color(0xFF052E2B))
        "md" -> Triple("MD", Color(0xFF64748B), Color.White)
        else -> Triple("TXT", Color(0xFF4B5563), Color.White)
    }
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(bg),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = if (label.length >= 3) 7.sp else 9.sp,
            fontWeight = FontWeight.Bold,
            color = fg,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun StepsTabContent(
    steps: List<WorkspaceStep>,
    onClearSteps: (() -> Unit)?
) {
    val expandedMap = remember { mutableStateMapOf<String, Boolean>() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        item(key = "steps-card") {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.SmartToy,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Agent Steps & Diff",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${steps.size} steps",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (onClearSteps != null && steps.isNotEmpty()) {
                            IconButton(onClick = onClearSteps, modifier = Modifier.size(28.dp)) {
                                Icon(
                                    imageVector = Icons.Rounded.ClearAll,
                                    contentDescription = "Clear steps",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    if (steps.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    imageVector = Icons.Rounded.Code,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(32.dp)
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = "No agent tool steps yet",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Ask Pi to search docs, inspect files, or edit code to see timeline & diffs here.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        steps.forEachIndexed { idx, step ->
                            val isExpanded = expandedMap[step.id] ?: (step.diffText != null && idx == steps.lastIndex)
                            StepTimelineRow(
                                step = step,
                                isLast = idx == steps.lastIndex,
                                expanded = isExpanded,
                                onToggleExpand = { expandedMap[step.id] = !isExpanded }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepTimelineRow(
    step: WorkspaceStep,
    isLast: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit
) {
    val dotColor = when {
        step.isError || step.status == WorkspaceStepStatus.ERROR -> JarvisColors.Red
        step.status == WorkspaceStepStatus.RUNNING -> JarvisColors.Amber
        step.toolName.equals("edit", true) || step.toolName.equals("write", true) -> JarvisColors.Indigo
        else -> JarvisColors.TealDark
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand)
            .padding(vertical = 2.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(20.dp)
        ) {
            Spacer(modifier = Modifier.height(5.dp))
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .height(if (expanded) 80.dp else 28.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = step.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                step.durationMs?.let { ms ->
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = if (ms >= 1000L) "${"%.1f".format(ms / 1000.0)}s" else "${ms}ms",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (step.diffText != null || step.detailText.isNotBlank()) {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (step.argsSummary.isNotBlank()) {
                Text(
                    text = step.argsSummary,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 8.dp, bottom = 10.dp)) {
                    if (!step.diffText.isNullOrBlank()) {
                        UnifiedDiffPreview(diffText = step.diffText)
                    } else if (step.detailText.isNotBlank()) {
                        Surface(
                            color = Color(0xFF0D1117),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = step.detailText.take(1500),
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = Color(0xFFD1D5DB)
                                ),
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(10.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedDiffPreview(diffText: String) {
    Surface(
        color = Color(0xFF0D1117),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 6.dp)
        ) {
            diffText.lineSequence().take(80).forEach { line ->
                val isAdd = line.startsWith("+") && !line.startsWith("+++")
                val isDel = line.startsWith("-") && !line.startsWith("---")
                val bg = when {
                    isAdd -> JarvisColors.DiffAddBg
                    isDel -> JarvisColors.DiffDelBg
                    else -> Color.Transparent
                }
                val fg = when {
                    isAdd -> Color(0xFF4ADE80)
                    isDel -> Color(0xFFF87171)
                    line.startsWith("---") || line.startsWith("+++") -> Color(0xFF9CA3AF)
                    else -> Color(0xFFD1D5DB)
                }
                Text(
                    text = line.ifEmpty { " " },
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = fg
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(bg)
                        .padding(horizontal = 10.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun TerminalTabContent(
    lines: List<TerminalLine>,
    isRunning: Boolean,
    isPtyMode: Boolean,
    onLaunchPiTui: () -> Unit,
    onSendCommand: (String) -> Unit,
    onInterrupt: () -> Unit,
    onSendRaw: (String) -> Unit,
    onPreviousHistory: () -> String,
    onNextHistory: () -> String,
    onClear: () -> Unit,
    onRestart: () -> Unit
) {
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) {
            listState.animateScrollToItem(lines.lastIndex)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // --- Console Output ---
        Surface(
            color = Color(0xFF0D1117),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Terminal,
                        contentDescription = null,
                        tint = Color(0xFF5EEAD4),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isPtyMode) "Live Pi PTY" else "BusyBox Shell",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Color(0xFFF3F4F6),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        color = JarvisColors.TealDark.copy(alpha = 0.25f),
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF).copy(alpha = 0.5f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onLaunchPiTui)
                    ) {
                        Text(
                            text = "Pi TUI",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF5EEAD4),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    TextButton(
                        onClick = onRestart,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Text("Restart", fontSize = 11.sp, color = Color(0xFF9CA3AF))
                    }
                    TextButton(
                        onClick = onClear,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Text("Clear", fontSize = 11.sp, color = Color(0xFF9CA3AF))
                    }
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (isRunning) JarvisColors.Emerald else JarvisColors.Red)
                    )
                }

                HorizontalDivider(color = Color(0xFF1F2937))

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(lines, key = { it.id }) { line ->
                        val baseColor = when {
                            line.isError -> Color(0xFFF87171)
                            line.isCommand -> Color(0xFF5EEAD4)
                            else -> Color(0xFFD1D5DB)
                        }
                        val annotated = remember(line.text, baseColor) {
                            AnsiTextParser.parse(line.text.ifEmpty { " " }, baseColor)
                        }
                        Text(
                            text = annotated,
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                lineHeight = 15.5.sp
                            )
                        )
                    }
                }
            }
        }

        // --- Input Bar ---
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                )
                Spacer(modifier = Modifier.width(8.dp))
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (input.isNotBlank()) {
                                onSendCommand(input)
                                input = ""
                            } else {
                                onSendRaw("\r")
                            }
                        }
                    ),
                    modifier = Modifier.weight(1f),
                    decorationBox = { innerTextField ->
                        if (input.isEmpty()) {
                            Text(
                                text = "Run pi, git, rg, node, or shell commands…",
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        innerTextField()
                    }
                )
                IconButton(
                    onClick = {
                        if (input.isNotBlank()) {
                            onSendCommand(input)
                            input = ""
                        } else {
                            onSendRaw("\r")
                        }
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = "Run command",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // --- Tactile Pi TUI Mobile Accessory Key Bar ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AccessoryKey("Tab", Modifier.width(50.dp)) { onSendRaw("\t") }
            AccessoryKey("Esc", Modifier.width(50.dp)) { onSendRaw("\u001B") }
            AccessoryKey("Ctrl+C", Modifier.width(64.dp)) { onInterrupt() }
            AccessoryKey("Ctrl+O", Modifier.width(64.dp)) { onSendRaw("\u000F") }
            AccessoryKey("/", Modifier.width(40.dp)) { input += "/" }
            AccessoryKey("@", Modifier.width(40.dp)) { input += "@" }
            AccessoryKey("↑", Modifier.width(40.dp)) {
                val prev = onPreviousHistory()
                if (prev.isNotEmpty()) input = prev
                else onSendRaw("\u001B[A")
            }
            AccessoryKey("↓", Modifier.width(40.dp)) {
                val next = onNextHistory()
                if (next.isNotEmpty()) input = next
                else onSendRaw("\u001B[B")
            }
            AccessoryKey("Enter", Modifier.width(60.dp)) {
                if (input.isNotBlank()) {
                    onSendCommand(input)
                    input = ""
                } else {
                    onSendRaw("\r")
                }
            }
        }
    }
}

@Composable
private fun AccessoryKey(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = if (label.length <= 2) FontFamily.Monospace else FontFamily.Default
                ),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun CodeViewerDialog(
    filePath: String,
    initialContent: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onDelete: () -> Unit
) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember(initialContent) { mutableStateOf(initialContent) }
    var confirmDelete by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = filePath,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (editing) {
                        IconButton(onClick = {
                            onSave(draft)
                            editing = false
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.Save,
                                contentDescription = "Save",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    } else {
                        IconButton(onClick = { editing = true }) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = "Edit",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    IconButton(onClick = { confirmDelete = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "Delete",
                            tint = JarvisColors.Red
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (editing) {
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = MaterialTheme.colorScheme.onBackground
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(14.dp)
                    )
                } else {
                    val highlighted = remember(draft, filePath) { highlightSyntax(draft) }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF0D1117))
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(14.dp)
                    ) {
                        Text(
                            text = highlighted,
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 18.sp
                            )
                        )
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete file?") },
            text = { Text("Permanently remove $filePath from this project?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) {
                    Text("Delete", color = JarvisColors.Red)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun NewEntryDialog(
    onDismiss: () -> Unit,
    onCreate: (relativePath: String, isFolder: Boolean) -> Unit
) {
    var path by remember { mutableStateOf("") }
    var isFolder by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isFolder) "New Folder" else "New File") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        color = if (!isFolder) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.clickable { isFolder = false }
                    ) {
                        Text(
                            "File",
                            color = if (!isFolder) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                    Surface(
                        color = if (isFolder) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.clickable { isFolder = true }
                    ) {
                        Text(
                            "Folder",
                            color = if (isFolder) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text(if (isFolder) "Folder path" else "Relative path (e.g. src/utils.js)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = path.isNotBlank(),
                onClick = { onCreate(path.trim(), isFolder) }
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun NewProjectDialog(
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Project") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Project name (e.g. todo-api)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = { onCreate(name.trim()) }
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun firstFilePath(nodes: List<ProjectFileNode>): String? {
    for (n in nodes) {
        if (!n.isDirectory) return n.relativePath
        val nested = firstFilePath(n.children)
        if (nested != null) return nested
    }
    return null
}

private val KEYWORD_REGEX = Regex(
    "\\b(const|let|var|function|return|export|import|from|async|await|if|else|for|while|class|fun|val|data|sealed|enum|true|false|null|new|try|catch|throw|def|extends|implements|override|private|public|internal|object|package|interface)\\b"
)
private val STRING_REGEX = Regex("""("[^"\\]*(?:\\.[^"\\]*)*"|'[^'\\]*(?:\\.[^'\\]*)*'|`[^`\\]*(?:\\.[^`\\]*)*`)""")
private val COMMENT_REGEX = Regex("""(//[^\n]*|/\*[\s\S]*?\*/|#[^\n]*)""")
private val NUMBER_REGEX = Regex("""\b\d+(\.\d+)?\b""")

private fun highlightSyntax(code: String): AnnotatedString = buildAnnotatedString {
    append(code)
    addStyle(SpanStyle(color = Color(0xFFE5E7EB)), 0, code.length)

    for (m in NUMBER_REGEX.findAll(code)) {
        addStyle(SpanStyle(color = Color(0xFFFBBF24)), m.range.first, m.range.last + 1)
    }
    for (m in KEYWORD_REGEX.findAll(code)) {
        addStyle(SpanStyle(color = Color(0xFF93C5FD), fontWeight = FontWeight.Medium), m.range.first, m.range.last + 1)
    }
    for (m in STRING_REGEX.findAll(code)) {
        addStyle(SpanStyle(color = Color(0xFF86EFAC)), m.range.first, m.range.last + 1)
    }
    for (m in COMMENT_REGEX.findAll(code)) {
        addStyle(SpanStyle(color = Color(0xFF6B7280)), m.range.first, m.range.last + 1)
    }
}
