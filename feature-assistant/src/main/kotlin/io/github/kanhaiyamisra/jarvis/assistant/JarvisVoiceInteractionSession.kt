package io.github.kanhaiyamisra.jarvis.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.view.View
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * Lightweight [LifecycleOwner] / [SavedStateRegistryOwner] / [ViewModelStoreOwner] adapter
 * enabling Jetpack Compose to render reliably inside a non-Activity [VoiceInteractionSession] window.
 */
private class ComposeSessionOwners : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val viewModelStore: ViewModelStore = ViewModelStore()

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    fun performCreate() {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    fun performResume() {
        if (lifecycleRegistry.currentState == Lifecycle.State.INITIALIZED) {
            performCreate()
        }
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    fun performPauseStop() {
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.currentState = Lifecycle.State.STARTED
            lifecycleRegistry.currentState = Lifecycle.State.CREATED
        }
    }

    fun performDestroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }

    fun attachTo(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
    }
}

/**
 * Renders the Gemini-style [AssistantOverlayUi] directly inside Android's system assistant overlay window.
 * Automatically unloads any on-demand LLM as soon as the session hides or is dismissed.
 */
class JarvisVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {

    private val owners = ComposeSessionOwners()
    private var composeView: ComposeView? = null
    private lateinit var controller: OnDemandAssistantController
    private lateinit var voiceEngine: AndroidOfflineVoiceEngine

    override fun onCreate() {
        super.onCreate()
        owners.performCreate()
        voiceEngine = AssistantOverlayCoordinator.getOrCreateVoiceEngine(context)
        controller = AssistantOverlayCoordinator.getOrCreateController(context)
    }

    override fun onCreateContentView(): View {
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            owners.attachTo(this)
            setContent {
                val state by controller.state.collectAsState()
                AssistantOverlayUi(
                    state = state,
                    onDismiss = { hide() },
                    onSubmitQuery = { query ->
                        voiceEngine.stopListening()
                        controller.submitQuery(query, initiatedByVoice = false)
                    },
                    onMicClick = { toggleListening() },
                    onConfirmAction = { id -> controller.confirmPendingAction(id) },
                    onCancelAction = { id -> controller.cancelPendingAction(id) },
                    onExpandToApp = {
                        val query = controller.state.value.transcript
                        AssistantOverlayCoordinator.currentDependencies().onExpandToApp?.invoke(context, query)
                        hide()
                    },
                    onOpenModelStore = {
                        AssistantOverlayCoordinator.currentDependencies().onOpenModelStore?.invoke(context)
                        hide()
                    }
                )
            }
        }
        window?.window?.decorView?.let { owners.attachTo(it) }
        composeView = view
        return view
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        window?.window?.decorView?.let { owners.attachTo(it) }
        composeView?.let { owners.attachTo(it) }
        owners.performResume()
        AssistantOverlayCoordinator.setOverlayVisible(true)
        AssistantOverlayCoordinator.triggerSubtleHaptic(context)
        startListeningIfPermitted()
    }

    override fun onHide() {
        owners.performPauseStop()
        AssistantOverlayCoordinator.dismissAndRelease()
        super.onHide()
    }

    override fun onDestroy() {
        AssistantOverlayCoordinator.dismissAndRelease()
        composeView = null
        owners.performDestroy()
        super.onDestroy()
    }

    private fun toggleListening() {
        if (controller.state.value.status == AssistantStatus.LISTENING) {
            voiceEngine.stopListening()
            controller.onVoiceAmplitude(0f)
        } else {
            startListeningIfPermitted()
        }
    }

    private fun startListeningIfPermitted() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            controller.onVoiceError("Grant Microphone permission in Jarvis to speak queries.")
            return
        }
        val lang = controller.state.value.languageTag
        controller.onListeningStarted(lang)
        voiceEngine.startListening(
            languageTag = lang,
            onPartial = { partial -> controller.onPartialTranscript(partial) },
            onFinal = { finalText -> controller.submitQuery(finalText, initiatedByVoice = true) },
            onError = { err -> controller.onVoiceError(err) }
        )
    }
}
