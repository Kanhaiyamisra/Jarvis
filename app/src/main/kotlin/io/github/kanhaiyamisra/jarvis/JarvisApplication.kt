package io.github.kanhaiyamisra.jarvis

import android.app.Application
import android.content.Intent
import io.github.kanhaiyamisra.jarvis.assistant.AssistantHostDependencies
import io.github.kanhaiyamisra.jarvis.assistant.AssistantModelSpec
import io.github.kanhaiyamisra.jarvis.assistant.AssistantOverlayCoordinator
import io.github.kanhaiyamisra.jarvis.assistant.FastPathCommand
import io.github.kanhaiyamisra.jarvis.common.data.PreferencesRepository
import io.github.kanhaiyamisra.jarvis.common.data.SecureApiKeyStore
import io.github.kanhaiyamisra.jarvis.common.model.InstalledModel
import io.github.kanhaiyamisra.jarvis.common.model.JarvisPreferences
import io.github.kanhaiyamisra.jarvis.common.model.ModelCategory
import io.github.kanhaiyamisra.jarvis.common.runtime.GlobalLlmMutex
import io.github.kanhaiyamisra.jarvis.common.runtime.LlmOwner
import io.github.kanhaiyamisra.jarvis.devicetools.DeterministicFastPath
import io.github.kanhaiyamisra.jarvis.devicetools.DeviceContextProvider
import io.github.kanhaiyamisra.jarvis.devicetools.DeviceToolsLoopbackServer
import io.github.kanhaiyamisra.jarvis.devicetools.JarvisDeviceToolsExecutor
import io.github.kanhaiyamisra.jarvis.engine.DiskKvCacheManager
import io.github.kanhaiyamisra.jarvis.engine.LlamaServerArgsBuilder
import io.github.kanhaiyamisra.jarvis.engine.LlamaServerBackend
import io.github.kanhaiyamisra.jarvis.engine.OomWatchdog
import io.github.kanhaiyamisra.jarvis.hardware.CpuTopology
import io.github.kanhaiyamisra.jarvis.hardware.MemoryTelemetry
import io.github.kanhaiyamisra.jarvis.runtime.RuntimeManager
import io.github.kanhaiyamisra.jarvis.store.LocalGgufImporter
import io.github.kanhaiyamisra.jarvis.store.ModelDownloadManager
import io.github.kanhaiyamisra.jarvis.workspace.PiBundleExtractor
import io.github.kanhaiyamisra.jarvis.workspace.PiEcosystemManager
import io.github.kanhaiyamisra.jarvis.workspace.PiRpcClient
import io.github.kanhaiyamisra.jarvis.workspace.ProjectManager
import io.github.kanhaiyamisra.jarvis.workspace.TerminalSessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

class JarvisApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::container.isInitialized) {
            container.onTrimMemory(level)
        }
    }
}

class AppContainer(val app: Application) {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val preferencesRepository = PreferencesRepository(app)
    val secureApiKeyStore = SecureApiKeyStore(app)
    val topology: CpuTopology by lazy { CpuTopology.detect() }

    private val _latestPrefs = MutableStateFlow(JarvisPreferences())
    val latestPrefs: StateFlow<JarvisPreferences> = _latestPrefs.asStateFlow()

    private val _installedModels = MutableStateFlow<List<InstalledModel>>(emptyList())
    val installedModels: StateFlow<List<InstalledModel>> = _installedModels.asStateFlow()

    private val _installedVoicePacks = MutableStateFlow<Set<String>>(emptySet())
    val installedVoicePacks: StateFlow<Set<String>> = _installedVoicePacks.asStateFlow()

    val runtimeManager = RuntimeManager.fromContext(app)
    val diskKvCacheManager = DiskKvCacheManager(
        cacheRootDir = File(app.cacheDir, "kv_cache"),
        engineVersionTag = LlamaServerArgsBuilder.PINNED_ENGINE_TAG
    )
    val workspaceLlamaBackend = LlamaServerBackend(
        nativeLibraryDir = File(app.applicationInfo.nativeLibraryDir),
        workDir = File(app.filesDir, "engine_workspace"),
        diskKvCacheManager = diskKvCacheManager
    )

    val deviceContextProvider = DeviceContextProvider(
        context = app,
        offlineOnlyModeProvider = { _latestPrefs.value.offlineOnlyMode },
        activeBackendProvider = {
            if (_latestPrefs.value.activeCloudProvider.name != "LOCAL") {
                _latestPrefs.value.activeCloudProvider.displayName
            } else {
                topology.gpuNote
            }
        },
        userNameProvider = { _latestPrefs.value.userName }
    )

    val deviceToolsExecutor = JarvisDeviceToolsExecutor(
        context = app,
        offlineOnlyModeProvider = { _latestPrefs.value.offlineOnlyMode },
        activeBackendProvider = { _latestPrefs.value.backendMode.name },
        userNameProvider = { _latestPrefs.value.userName },
        tier2EnabledProvider = {
            BuildConfig.HAS_ACCESSIBILITY_SERVICE && _latestPrefs.value.tier2AccessibilityEnabled
        }
    )

    val deviceBridgeServer = DeviceToolsLoopbackServer(deviceToolsExecutor)

    val projectManager = ProjectManager(File(app.filesDir, "projects"))
    val terminalManager = TerminalSessionManager(runtimeManager)
    val piBundleExtractor = PiBundleExtractor.fromContext(
        context = app,
        busyBoxBinary = File(runtimeManager.binDir, "busybox")
    )
    val piEcosystemManager = PiEcosystemManager(
        agentDir = File(app.filesDir, "pi-agent-home"),
        extensionsDir = File(app.filesDir, "pi-agent/extensions")
    )
    val piRpcClient = PiRpcClient(runtimeManager)

    val downloadManager = ModelDownloadManager(app, preferencesRepository)
    val localGgufImporter = LocalGgufImporter(app, preferencesRepository)

    val oomWatchdog = OomWatchdog(
        memoryProvider = { MemoryTelemetry.snapshot(app) },
        onSoftPressure = { /* Surface in UI banner via active tier */ },
        onCriticalPressure = { _, reason ->
            workspaceLlamaBackend.stop("OOM Watchdog: $reason")
            GlobalLlmMutex.evictIfOwner(LlmOwner.ASSISTANT, "OOM Watchdog: $reason")
        }
    )

    val chatOrchestrator = LocalChatOrchestrator(this)

    init {
        appScope.launch {
            preferencesRepository.preferencesFlow.collect { _latestPrefs.value = it }
        }
        appScope.launch {
            preferencesRepository.installedModelsFlow.collect { _installedModels.value = it }
        }
        appScope.launch {
            preferencesRepository.installedVoicePacksFlow.collect { _installedVoicePacks.value = it }
        }
        appScope.launch {
            runtimeManager.installShims()
            runCatching { deviceBridgeServer.start() }
        }

        // Enforce strict Single-LLM RAM exclusivity between Workspace and Assistant
        GlobalLlmMutex.registerEvictCallback(LlmOwner.WORKSPACE) { reason ->
            piRpcClient.abort()
            workspaceLlamaBackend.stop(reason)
        }

        oomWatchdog.start(appScope)

        AssistantOverlayCoordinator.configure(
            AssistantHostDependencies(
                deviceToolExecutor = deviceToolsExecutor,
                fastPathHandler = { query ->
                    DeterministicFastPath.match(query)?.let { m ->
                        FastPathCommand(m.toolName, m.args)
                    }
                },
                assistantModelProvider = { resolveAssistantModel() },
                preferencesRepository = preferencesRepository,
                onExpandToApp = { ctx, query ->
                    val intent = Intent(ctx, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        if (query.isNotBlank()) putExtra(EXTRA_PREFILL_QUERY, query)
                        putExtra(EXTRA_START_ROUTE, "home")
                    }
                    ctx.startActivity(intent)
                },
                onOpenModelStore = { ctx ->
                    val intent = Intent(ctx, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(EXTRA_START_ROUTE, "store_assistant")
                    }
                    ctx.startActivity(intent)
                }
            )
        )
    }

    fun resolveAssistantModel(): AssistantModelSpec? {
        val prefs = _latestPrefs.value
        val models = _installedModels.value
        val picked = models.firstOrNull { it.id == prefs.activeAssistantModelId }
            ?: models.firstOrNull { it.category == ModelCategory.FAST_ASSISTANT }
            ?: return null
        val file = File(picked.filePath)
        if (!file.exists()) return null
        return AssistantModelSpec(
            id = picked.id,
            displayName = picked.displayName,
            ggufFile = file,
            contextSize = 2048
        )
    }

    fun resolveCodingModel(): InstalledModel? {
        val prefs = _latestPrefs.value
        val models = _installedModels.value
        return models.firstOrNull { it.id == prefs.activeCodingModelId }
            ?: models.firstOrNull { it.category == ModelCategory.CODING_EVERYDAY }
            ?: models.firstOrNull { it.category == ModelCategory.OPTIONAL_ADVANCED }
            ?: models.firstOrNull()
    }

    fun onTrimMemory(level: Int) {
        appScope.launch { oomWatchdog.onTrimMemory(level) }
    }

    companion object {
        const val EXTRA_PREFILL_QUERY = "jarvis_prefill_query"
        const val EXTRA_START_ROUTE = "jarvis_start_route"
    }
}
