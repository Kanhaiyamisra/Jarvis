package io.github.kanhaiyamisra.jarvis.assistant

import android.service.voice.VoiceInteractionService

/**
 * Android `ROLE_ASSISTANT` entry point.
 * Keeps zero LLM RAM resident when idle; on-demand sessions are presented by [JarvisVoiceInteractionSessionService].
 */
class JarvisVoiceInteractionService : VoiceInteractionService() {

    override fun onReady() {
        super.onReady()
        // Intentionally does NOT load any LLM or auto-start microphone FGS from background.
        // Wake-word listening is strictly opt-in and started from foreground UI.
    }
}
