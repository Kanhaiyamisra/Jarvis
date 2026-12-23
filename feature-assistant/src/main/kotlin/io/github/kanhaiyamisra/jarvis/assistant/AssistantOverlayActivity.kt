package io.github.kanhaiyamisra.jarvis.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat

/**
 * Translucent Activity hosting the exact same [AssistantOverlayUi] composable as [JarvisVoiceInteractionSession],
 * used for wake-word detections, Quick Settings Tile taps, and Home shortcuts.
 * Enforces immediate LLM unload + mutex release on dismiss or `onStop()`.
 */
class AssistantOverlayActivity : ComponentActivity() {

    private lateinit var controller: OnDemandAssistantController
    private lateinit var voiceEngine: AndroidOfflineVoiceEngine

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startVoiceListening()
        } else {
            controller.onVoiceError("Microphone permission denied. Type a query below.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        voiceEngine = AssistantOverlayCoordinator.getOrCreateVoiceEngine(this)
        controller = AssistantOverlayCoordinator.getOrCreateController(this)

        setContent {
            val state by controller.state.collectAsState()
            AssistantOverlayUi(
                state = state,
                onDismiss = { closeOverlay() },
                onSubmitQuery = { query ->
                    voiceEngine.stopListening()
                    controller.submitQuery(query, initiatedByVoice = false)
                },
                onMicClick = { toggleMic() },
                onConfirmAction = { id -> controller.confirmPendingAction(id) },
                onCancelAction = { id -> controller.cancelPendingAction(id) },
                onExpandToApp = {
                    val query = controller.state.value.transcript
                    AssistantOverlayCoordinator.currentDependencies().onExpandToApp?.invoke(this, query)
                    closeOverlay()
                },
                onOpenModelStore = {
                    AssistantOverlayCoordinator.currentDependencies().onOpenModelStore?.invoke(this)
                    closeOverlay()
                }
            )
        }

        handleTriggerIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTriggerIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        AssistantOverlayCoordinator.setOverlayVisible(true)
    }

    override fun onStop() {
        super.onStop()
        AssistantOverlayCoordinator.dismissAndRelease()
    }

    private fun handleTriggerIntent(triggerIntent: Intent?) {
        val autoListen = triggerIntent?.getBooleanExtra(AssistantOverlayCoordinator.EXTRA_AUTO_LISTEN, true) ?: true
        if (autoListen) {
            if (hasMicPermission()) {
                startVoiceListening()
            } else {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    private fun toggleMic() {
        if (controller.state.value.status == AssistantStatus.LISTENING) {
            voiceEngine.stopListening()
            controller.onVoiceAmplitude(0f)
        } else if (hasMicPermission()) {
            startVoiceListening()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startVoiceListening() {
        val lang = controller.state.value.languageTag
        controller.onListeningStarted(lang)
        voiceEngine.startListening(
            languageTag = lang,
            onPartial = { partial -> controller.onPartialTranscript(partial) },
            onFinal = { finalText -> controller.submitQuery(finalText, initiatedByVoice = true) },
            onError = { err -> controller.onVoiceError(err) }
        )
    }

    private fun closeOverlay() {
        AssistantOverlayCoordinator.dismissAndRelease()
        finish()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
}
