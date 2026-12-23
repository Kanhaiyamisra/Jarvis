package io.github.kanhaiyamisra.jarvis

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.kanhaiyamisra.jarvis.assistant.AndroidOfflineVoiceEngine
import io.github.kanhaiyamisra.jarvis.assistant.KwsPhraseConfig
import io.github.kanhaiyamisra.jarvis.assistant.WakeWordService
import io.github.kanhaiyamisra.jarvis.assistant.WakeWordSetupScreen
import io.github.kanhaiyamisra.jarvis.common.model.ModelCategory
import io.github.kanhaiyamisra.jarvis.common.runtime.ApprovalBus
import io.github.kanhaiyamisra.jarvis.common.theme.JarvisTheme
import io.github.kanhaiyamisra.jarvis.common.theme.ThemeMode
import io.github.kanhaiyamisra.jarvis.settings.OnboardingScreen
import io.github.kanhaiyamisra.jarvis.settings.SettingsScreen
import io.github.kanhaiyamisra.jarvis.store.ModelStoreScreen
import io.github.kanhaiyamisra.jarvis.ui.HomeChatScreen
import io.github.kanhaiyamisra.jarvis.workspace.WorkspaceScreen
import io.github.kanhaiyamisra.jarvis.workspace.WorkspaceTab
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var container: AppContainer
    private lateinit var voiceEngine: AndroidOfflineVoiceEngine
    private var sharedImagesState = mutableStateOf<List<Uri>>(emptyList())
    private var prefillQueryState = mutableStateOf("")
    private var pendingStartRoute = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        container = (application as JarvisApplication).container
        voiceEngine = AndroidOfflineVoiceEngine(this)
        handleIncomingIntent(intent)
        val initialPrefs = container.latestPrefs.value

        setContent {
            val prefs by container.preferencesRepository.preferencesFlow.collectAsState(
                initial = initialPrefs
            )
            val installedModels by container.installedModels.collectAsState()
            val installedVoicePacks by container.installedVoicePacks.collectAsState()
            val chatState by container.chatOrchestrator.state.collectAsState()
            val pendingApprovals by ApprovalBus.pendingQueue.collectAsState()
            val piSteps by container.piRpcClient.steps.collectAsState()

            val navController = rememberNavController()
            val scope = rememberCoroutineScope()

            var composerText by remember { mutableStateOf("") }
            var attachedImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
            var isListening by remember { mutableStateOf(false) }
            var cameraTempUri by remember { mutableStateOf<Uri?>(null) }
            var workspaceInitialTab by remember { mutableStateOf(WorkspaceTab.FILES) }

            val incomingShared by sharedImagesState
            val incomingPrefill by prefillQueryState
            val targetRoute by pendingStartRoute

            LaunchedEffect(incomingShared) {
                if (incomingShared.isNotEmpty()) {
                    attachedImages = (attachedImages + incomingShared).distinct()
                    sharedImagesState.value = emptyList()
                }
            }
            LaunchedEffect(incomingPrefill) {
                if (incomingPrefill.isNotBlank()) {
                    composerText = incomingPrefill
                    prefillQueryState.value = ""
                }
            }
            LaunchedEffect(targetRoute) {
                targetRoute?.let { r ->
                    pendingStartRoute.value = null
                    when (r) {
                        "store_assistant" -> navController.navigate("store/assistant")
                        "home" -> navController.navigate("home")
                    }
                }
            }

            // Pickers: Gallery multi-image, Camera capture via FileProvider, SAF .gguf import
            val galleryLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.PickMultipleVisualMedia(maxItems = 6)
            ) { uris ->
                if (uris.isNotEmpty()) {
                    attachedImages = (attachedImages + uris).distinct()
                }
            }

            val cameraLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.TakePicture()
            ) { ok ->
                val uri = cameraTempUri
                if (ok && uri != null) {
                    attachedImages = attachedImages + uri
                }
            }

            val cameraPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) {
                    val uri = createTempCaptureUri()
                    cameraTempUri = uri
                    cameraLauncher.launch(uri)
                } else {
                    Toast.makeText(this, "Camera permission required to take photos", Toast.LENGTH_SHORT).show()
                }
            }

            val micPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) {
                    isListening = true
                    voiceEngine.startListening(
                        languageTag = if (prefs.language.contains("Hindi", true)) "hi-IN" else "en-IN",
                        onPartial = { partial -> composerText = partial },
                        onFinal = { finalText ->
                            isListening = false
                            composerText = finalText
                        },
                        onError = { err ->
                            isListening = false
                            Toast.makeText(this, err, Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }

            val importGgufLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) {
                    scope.launch {
                        Toast.makeText(this@MainActivity, "Importing .gguf & parsing header…", Toast.LENGTH_SHORT).show()
                        val res = container.localGgufImporter.importLocalGguf(uri)
                        res.onSuccess { model ->
                            Toast.makeText(
                                this@MainActivity,
                                "Imported ${model.displayName} (${model.architecture})",
                                Toast.LENGTH_LONG
                            ).show()
                        }.onFailure { err ->
                            Toast.makeText(
                                this@MainActivity,
                                "Import failed: ${err.message}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }

            val notifPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { /* optional */ }

            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            val themeMode = ThemeMode.entries.firstOrNull { it.name == prefs.themeMode } ?: ThemeMode.SYSTEM
            val startDest = if (prefs.onboardingCompleted) "home" else "onboarding"

            JarvisTheme(themeMode = themeMode) {
                NavHost(navController = navController, startDestination = startDest) {
                    composable("onboarding") {
                        OnboardingScreen(
                            preferences = prefs,
                            onComplete = { updated ->
                                scope.launch {
                                    container.preferencesRepository.update { ed ->
                                        ed.onboardingCompleted(true)
                                        ed.userName(updated.userName)
                                        ed.language(updated.language)
                                        ed.goals(updated.goals)
                                        ed.codingStack(updated.codingStack)
                                        ed.assistantTone(updated.assistantTone)
                                    }
                                    navController.navigate("home") {
                                        popUpTo("onboarding") { inclusive = true }
                                    }
                                }
                            },
                            onSetupVoiceLaterClick = {
                                navController.navigate("wake_words")
                            }
                        )
                    }

                    composable("home") {
                        HomeChatScreen(
                            prefs = prefs,
                            chatState = chatState,
                            pendingApprovals = pendingApprovals,
                            attachedImages = attachedImages,
                            composerText = composerText,
                            isListeningVoice = isListening,
                            onComposerChange = { composerText = it },
                            onModeSwitch = { mode ->
                                scope.launch { container.preferencesRepository.update { it.appMode(mode) } }
                            },
                            onToggleWebSearch = {
                                scope.launch {
                                    container.preferencesRepository.update {
                                        if (prefs.offlineOnlyMode) {
                                            it.offlineOnlyMode(false)
                                            it.webSearchEnabled(true)
                                        } else {
                                            it.webSearchEnabled(!prefs.webSearchEnabled)
                                        }
                                    }
                                }
                            },
                            onToggleOfflineOnly = {
                                scope.launch {
                                    container.preferencesRepository.update {
                                        it.offlineOnlyMode(!prefs.offlineOnlyMode)
                                    }
                                }
                            },
                            onToggleDeepThink = {
                                scope.launch {
                                    container.preferencesRepository.update {
                                        it.deepThinkEnabled(!prefs.deepThinkEnabled)
                                    }
                                }
                            },
                            onSend = {
                                val text = composerText
                                val imgs = attachedImages
                                composerText = ""
                                attachedImages = emptyList()
                                container.chatOrchestrator.sendMessage(text, imgs)
                            },
                            onStop = { container.chatOrchestrator.stopGeneration() },
                            onPickGalleryImages = {
                                galleryLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onCaptureCamera = {
                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                    val uri = createTempCaptureUri()
                                    cameraTempUri = uri
                                    cameraLauncher.launch(uri)
                                } else {
                                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            },
                            onRemoveImage = { uri -> attachedImages = attachedImages.filterNot { it == uri } },
                            onMicClick = {
                                if (isListening) {
                                    voiceEngine.stopListening()
                                    isListening = false
                                } else if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                    isListening = true
                                    voiceEngine.startListening(
                                        languageTag = if (prefs.language.contains("Hindi", true)) "hi-IN" else "en-IN",
                                        onPartial = { composerText = it },
                                        onFinal = {
                                            isListening = false
                                            composerText = it
                                        },
                                        onError = {
                                            isListening = false
                                            Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                } else {
                                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            onOpenFiles = {
                                workspaceInitialTab = WorkspaceTab.FILES
                                navController.navigate("workspace")
                            },
                            onOpenTerminal = {
                                workspaceInitialTab = WorkspaceTab.TERMINAL
                                navController.navigate("workspace")
                            },
                            onOpenStore = { navController.navigate("store/coding") },
                            onOpenSettings = { navController.navigate("settings") },
                            onApprovalDecision = { id, decision -> ApprovalBus.resolve(id, decision) }
                        )
                    }

                    composable("workspace") {
                        WorkspaceScreen(
                            projectManager = container.projectManager,
                            terminalManager = container.terminalManager,
                            piClient = container.piRpcClient,
                            externalSteps = piSteps,
                            initialProjectId = prefs.activeProjectId,
                            initialTab = workspaceInitialTab,
                            onProjectChanged = { pid ->
                                scope.launch { container.preferencesRepository.update { it.activeProjectId(pid) } }
                            },
                            onOpenChat = { navController.popBackStack("home", false) },
                            onBack = { navController.popBackStack() },
                            onSafUriSelected = { uri ->
                                scope.launch {
                                    runCatching {
                                        contentResolver.takePersistableUriPermission(
                                            android.net.Uri.parse(uri),
                                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                        )
                                    }
                                    container.preferencesRepository.update { it.safFolderUri(uri) }
                                }
                            }
                        )
                    }

                    composable("store/{tab}") { backStack ->
                        val tabArg = backStack.arguments?.getString("tab") ?: "coding"
                        val initCategory = when (tabArg) {
                            "assistant" -> ModelCategory.FAST_ASSISTANT
                            "voice" -> ModelCategory.VOICE_PACKS
                            else -> ModelCategory.CODING_EVERYDAY
                        }
                        ModelStoreScreen(
                            preferences = prefs,
                            preferencesRepository = container.preferencesRepository,
                            installedModels = installedModels,
                            installedVoicePacks = installedVoicePacks,
                            downloadManager = container.downloadManager,
                            onImportGgufClick = {
                                importGgufLauncher.launch(arrayOf("application/octet-stream", "*/*"))
                            },
                            initialCategory = initCategory,
                            onBackClick = { navController.popBackStack() }
                        )
                    }

                    composable("settings") {
                        SettingsScreen(
                            preferences = prefs,
                            preferencesRepository = container.preferencesRepository,
                            installedModels = installedModels,
                            installedVoicePacks = installedVoicePacks,
                            onBackClick = { navController.popBackStack() },
                            onOpenWakeWordsClick = { navController.navigate("wake_words") },
                            onOpenModelStoreClick = { navController.navigate("store/voice") },
                            hasAccessibilityService = BuildConfig.HAS_ACCESSIBILITY_SERVICE
                        )
                    }

                    composable("wake_words") {
                        val kwsConfig = KwsPhraseConfig(
                            heyJarvis = prefs.wakeHeyJarvis,
                            okayJarvis = prefs.wakeOkayJarvis,
                            jarvis = prefs.wakeJarvis,
                            sensitivity = prefs.wakeSensitivity,
                            secondPassVerify = prefs.wakeSecondPassVerify
                        )
                        WakeWordSetupScreen(
                            config = kwsConfig,
                            onConfigChange = { updated ->
                                scope.launch {
                                    container.preferencesRepository.update { ed ->
                                        ed.wakeHeyJarvis(updated.heyJarvis)
                                        ed.wakeOkayJarvis(updated.okayJarvis)
                                        ed.wakeJarvis(updated.jarvis)
                                        ed.wakeSensitivity(updated.sensitivity)
                                        ed.wakeSecondPassVerify(updated.secondPassVerify)
                                    }
                                }
                            },
                            onBack = { navController.popBackStack() },
                            onFinish = {
                                // Android 14+ requires starting FGS microphone from foreground UI
                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                    WakeWordService.startFromForeground(this@MainActivity)
                                }
                                navController.popBackStack()
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        voiceEngine.shutdown()
        super.onDestroy()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        intent.getStringExtra(AppContainer.EXTRA_PREFILL_QUERY)?.let {
            if (it.isNotBlank()) prefillQueryState.value = it
        }
        intent.getStringExtra(AppContainer.EXTRA_START_ROUTE)?.let {
            if (it.isNotBlank()) pendingStartRoute.value = it
        }
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (uri != null) sharedImagesState.value = listOf(uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (!uris.isNullOrEmpty()) sharedImagesState.value = uris
            }
        }
    }

    private fun createTempCaptureUri(): Uri {
        val dir = File(cacheDir, "captures").apply { mkdirs() }
        val file = File(dir, "jarvis_${System.currentTimeMillis()}.jpg")
        return FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
    }
}
