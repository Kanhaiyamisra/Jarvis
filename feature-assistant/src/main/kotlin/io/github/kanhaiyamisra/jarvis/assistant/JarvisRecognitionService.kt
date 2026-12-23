package io.github.kanhaiyamisra.jarvis.assistant

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Bridges system [RecognitionService] binding required by `voice_interaction_service.xml`
 * directly to [AndroidOfflineVoiceEngine] with offline-preferred recognition.
 */
class JarvisRecognitionService : RecognitionService() {

    private var voiceEngine: AndroidOfflineVoiceEngine? = null

    override fun onCreate() {
        super.onCreate()
        voiceEngine = AssistantOverlayCoordinator.getOrCreateVoiceEngine(this)
    }

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        val engine = voiceEngine ?: AssistantOverlayCoordinator.getOrCreateVoiceEngine(this).also {
            voiceEngine = it
        }
        val lang = recognizerIntent?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)?.takeIf { it.isNotBlank() }
            ?: "en-IN"
        runCatching { listener?.readyForSpeech(Bundle()) }
        engine.startListening(
            languageTag = lang,
            onPartial = { partial ->
                val bundle = Bundle().apply {
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(partial))
                }
                runCatching { listener?.partialResults(bundle) }
            },
            onFinal = { finalText ->
                runCatching { listener?.endOfSpeech() }
                val bundle = Bundle().apply {
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(finalText))
                }
                runCatching { listener?.results(bundle) }
            },
            onError = { _ ->
                runCatching { listener?.error(SpeechRecognizer.ERROR_NO_MATCH) }
            }
        )
    }

    override fun onCancel(listener: Callback?) {
        voiceEngine?.stopListening()
    }

    override fun onStopListening(listener: Callback?) {
        voiceEngine?.stopListening()
        runCatching { listener?.endOfSpeech() }
    }
}
