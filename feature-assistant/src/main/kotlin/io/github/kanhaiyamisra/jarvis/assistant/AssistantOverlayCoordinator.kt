package io.github.kanhaiyamisra.jarvis.assistant

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.content.getSystemService
import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceToolExecutor
import io.github.kanhaiyamisra.jarvis.common.contracts.VoiceEngine
import io.github.kanhaiyamisra.jarvis.common.data.PreferencesRepository
import io.github.kanhaiyamisra.jarvis.engine.LlamaServerBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

enum class OverlayTriggerSource {
    WAKE_WORD,
    ROLE_ASSISTANT,
    QS_TILE,
    IN_APP
}

data class OverlayLaunchRequest(
    val source: OverlayTriggerSource,
    val detectedPhrase: String? = null,
    val detectedConfidence: Float? = null,
    val autoStartListening: Boolean = true,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Host dependencies injected once from `:app` so `feature-assistant` stays cleanly decoupled
 * from `feature-device-tools` concrete implementations and navigation hosts.
 */
data class AssistantHostDependencies(
    val deviceToolExecutor: DeviceToolExecutor? = null,
    val fastPathHandler: ((String) -> FastPathCommand?)? = null,
    val assistantModelProvider: () -> AssistantModelSpec? = { null },
    val preferencesRepository: PreferencesRepository? = null,
    val onExpandToApp: ((Context, String) -> Unit)? = null,
    val onOpenModelStore: ((Context) -> Unit)? = null
)

/**
 * Process-wide coordinator linking [WakeWordService], [JarvisVoiceInteractionService],
 * [JarvisAssistantTileService], and [AssistantOverlayActivity].
 */
object AssistantOverlayCoordinator {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var dependencies: AssistantHostDependencies = AssistantHostDependencies()

    @Volatile
    private var sharedVoiceEngine: AndroidOfflineVoiceEngine? = null

    @Volatile
    private var sharedController: OnDemandAssistantController? = null

    @Volatile
    private var sharedBackend: LlamaServerBackend? = null

    private val _lastWakeEvent = MutableStateFlow<WakeDetectionEvent?>(null)
    val lastWakeEvent: StateFlow<WakeDetectionEvent?> = _lastWakeEvent.asStateFlow()

    private val _overlayRequests = MutableSharedFlow<OverlayLaunchRequest>(extraBufferCapacity = 8)
    val overlayRequests: SharedFlow<OverlayLaunchRequest> = _overlayRequests.asSharedFlow()

    private val _isOverlayActive = MutableStateFlow(false)
    val isOverlayActive: StateFlow<Boolean> = _isOverlayActive.asStateFlow()

    /**
     * Configures host dependencies from `:app` (call once in `Application.onCreate()` or `MainActivity`).
     */
    fun configure(deps: AssistantHostDependencies) {
        dependencies = deps
        // Rebuild controller cleanly on next request if it wasn't active yet
        if (!_isOverlayActive.value) {
            sharedController = null
        }
    }

    fun currentDependencies(): AssistantHostDependencies = dependencies

    fun getOrCreateVoiceEngine(context: Context): AndroidOfflineVoiceEngine {
        return sharedVoiceEngine ?: synchronized(this) {
            sharedVoiceEngine ?: AndroidOfflineVoiceEngine(
                context = context.applicationContext,
                onRmsAmplitude = { amp -> sharedController?.onVoiceAmplitude(amp) }
            ).also { sharedVoiceEngine = it }
        }
    }

    fun getOrCreateController(context: Context): OnDemandAssistantController {
        return sharedController ?: synchronized(this) {
            sharedController ?: buildController(context.applicationContext).also { sharedController = it }
        }
    }

    fun setOverlayVisible(visible: Boolean) {
        _isOverlayActive.value = visible
    }

    /**
     * Triggered by [WakeWordService] when a verified wake phrase is spotted.
     * Emits haptic tick + broadcasts detection + opens translucent overlay.
     */
    fun onWakeDetected(context: Context, event: WakeDetectionEvent) {
        _lastWakeEvent.value = event
        triggerSubtleHaptic(context)
        launchOverlay(
            context = context,
            source = OverlayTriggerSource.WAKE_WORD,
            detectedPhrase = event.phrase,
            detectedConfidence = event.confidenceEstimate,
            autoStartListening = true
        )
    }

    fun launchOverlay(
        context: Context,
        source: OverlayTriggerSource,
        detectedPhrase: String? = null,
        detectedConfidence: Float? = null,
        autoStartListening: Boolean = true
    ) {
        val request = OverlayLaunchRequest(
            source = source,
            detectedPhrase = detectedPhrase,
            detectedConfidence = detectedConfidence,
            autoStartListening = autoStartListening
        )
        _overlayRequests.tryEmit(request)

        val intent = Intent(context, AssistantOverlayActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_TRIGGER_SOURCE, source.name)
            putExtra(EXTRA_AUTO_LISTEN, autoStartListening)
            detectedPhrase?.let { putExtra(EXTRA_DETECTED_PHRASE, it) }
            detectedConfidence?.let { putExtra(EXTRA_DETECTED_CONFIDENCE, it) }
        }
        runCatching { context.startActivity(intent) }
    }

    fun triggerSubtleHaptic(context: Context) {
        runCatching {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService<VibratorManager>()?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator?.hasVibrator() == true) {
                vibrator.vibrate(VibrationEffect.createOneShot(28L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    fun dismissAndRelease() {
        _isOverlayActive.value = false
        val controller = sharedController ?: return
        appScope.launch { controller.dismiss() }
    }

    fun releaseVoiceEngine() {
        synchronized(this) {
            sharedVoiceEngine?.shutdown()
            sharedVoiceEngine = null
        }
    }

    private fun buildController(appContext: Context): OnDemandAssistantController {
        val voice: VoiceEngine = getOrCreateVoiceEngine(appContext)
        val backend = sharedBackend ?: LlamaServerBackend(
            nativeLibraryDir = File(appContext.applicationInfo.nativeLibraryDir),
            workDir = File(appContext.filesDir, "assistant_engine")
        ).also { sharedBackend = it }

        val deps = dependencies
        return OnDemandAssistantController(
            deviceToolExecutor = deps.deviceToolExecutor,
            fastPathHandler = deps.fastPathHandler,
            installedAssistantModelProvider = deps.assistantModelProvider,
            engineDriver = LlamaServerAssistantDriver(backend),
            speakCallback = { text, lang -> voice.speak(text, lang) },
            stopVoiceCallback = {
                voice.stopListening()
                voice.stopSpeaking()
            }
        )
    }

    const val EXTRA_TRIGGER_SOURCE = "jarvis.overlay.trigger_source"
    const val EXTRA_AUTO_LISTEN = "jarvis.overlay.auto_listen"
    const val EXTRA_DETECTED_PHRASE = "jarvis.overlay.detected_phrase"
    const val EXTRA_DETECTED_CONFIDENCE = "jarvis.overlay.detected_confidence"
}
