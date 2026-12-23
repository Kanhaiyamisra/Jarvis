package io.github.kanhaiyamisra.jarvis.assistant

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import io.github.kanhaiyamisra.jarvis.common.contracts.VoiceEngine
import io.github.kanhaiyamisra.jarvis.common.model.CuratedCatalog
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

data class VoicePackStatus(
    val id: String,
    val displayName: String,
    val type: String, // "STT" or "TTS"
    val engine: String,
    val directory: File,
    val isFilesPresent: Boolean,
    val totalBytes: Long
)

data class OfflineLanguageAvailability(
    val languageTag: String,
    val sttAvailableOffline: Boolean,
    val ttsAvailableOffline: Boolean,
    val shouldPromptDownload: Boolean,
    val hintMessage: String
)

/**
 * Inspects `filesDir/voice_packs/<id>/` honestly for downloaded Sherpa-ONNX Whisper / Piper / Kokoro packs.
 * Never reports a pack as ready unless real model files exist on disk.
 */
class VoicePackRegistry(private val filesDir: File) {

    val voicePacksRoot: File = File(filesDir, VOICE_PACKS_DIR)

    fun getPackDirectory(packId: String): File = File(voicePacksRoot, packId)

    fun detectInstalledPacks(): List<VoicePackStatus> {
        return CuratedCatalog.VOICE_PACKS.map { spec ->
            val dir = getPackDirectory(spec.id)
            val modelFiles = if (dir.isDirectory) {
                dir.walkTopDown()
                    .filter { it.isFile && it.length() > 0L && hasModelExtension(it.name) }
                    .toList()
            } else {
                emptyList()
            }
            VoicePackStatus(
                id = spec.id,
                displayName = spec.displayName,
                type = spec.type,
                engine = spec.engine,
                directory = dir,
                isFilesPresent = modelFiles.isNotEmpty(),
                totalBytes = modelFiles.sumOf { it.length() }
            )
        }
    }

    fun installedPackIds(): Set<String> =
        detectInstalledPacks().filter { it.isFilesPresent }.map { it.id }.toSet()

    fun isPackPresent(packId: String): Boolean =
        detectInstalledPacks().any { it.id == packId && it.isFilesPresent }

    fun statusSummary(selectedSttId: String, selectedTtsId: String): String {
        val detected = detectInstalledPacks().filter { it.isFilesPresent }
        val sttNote = if (selectedSttId != "builtin" && detected.any { it.id == selectedSttId && it.type == "STT" }) {
            "STT pack staged ($selectedSttId; using Android built-in fallback until native ASR loader active)"
        } else {
            "STT: Android built-in offline"
        }
        val ttsNote = if (selectedTtsId != "builtin" && detected.any { it.id == selectedTtsId && it.type == "TTS" }) {
            "TTS pack staged ($selectedTtsId; using Android built-in fallback until native TTS loader active)"
        } else {
            "TTS: Android built-in offline"
        }
        return "$sttNote · $ttsNote"
    }

    private fun hasModelExtension(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.endsWith(".onnx") || lower.endsWith(".bin") || lower.endsWith(".gguf") || lower.endsWith(".tflite")
    }

    companion object {
        const val VOICE_PACKS_DIR = "voice_packs"
    }
}

/**
 * Offline-first [VoiceEngine] backed by Android's built-in on-device `SpeechRecognizer` (API 31+)
 * and offline-preferred `TextToSpeech` (`en-IN` / `hi-IN`).
 * Also exposes [voicePackRegistry] to honestly detect optional downloaded Whisper/Piper/Kokoro packs.
 */
class AndroidOfflineVoiceEngine(
    context: Context,
    val voicePackRegistry: VoicePackRegistry = VoicePackRegistry(context.applicationContext.filesDir),
    private val onRmsAmplitude: ((Float) -> Unit)? = null
) : VoiceEngine {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var speechRecognizer: SpeechRecognizer? = null
    private var usingOnDeviceRecognizer: Boolean = false
    private var tts: TextToSpeech? = null
    private var ttsReady: Boolean = false
    private val pendingSpeech = ArrayDeque<PendingUtterance>()
    private val utteranceCallbacks = mutableMapOf<String, () -> Unit>()

    override val sttEngineId: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        ) {
            "android-on-device-stt"
        } else {
            "android-offline-preferred-stt"
        }

    override val ttsEngineId: String = "android-builtin-tts"

    init {
        runOnMain { initTtsLocked() }
    }

    override fun startListening(
        languageTag: String,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        runOnMain {
            stopListeningLocked()
            val recognizer = createBestSpeechRecognizer()
                ?: run {
                    onError("No speech recognition engine available on this device.")
                    return@runOnMain
                }
            speechRecognizer = recognizer

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    onRmsAmplitude?.invoke(normalized)
                }

                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    onRmsAmplitude?.invoke(0f)
                }

                override fun onError(error: Int) {
                    onRmsAmplitude?.invoke(0f)
                    val message = mapSpeechError(error)
                    destroyRecognizerLocked()
                    onError(message)
                }

                override fun onResults(results: Bundle?) {
                    onRmsAmplitude?.invoke(0f)
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    destroyRecognizerLocked()
                    if (text.isNotEmpty()) {
                        onFinal(text)
                    } else {
                        onError("No speech recognized.")
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty()) {
                        onPartial(partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            }

            runCatching {
                recognizer.startListening(intent)
            }.onFailure { e ->
                destroyRecognizerLocked()
                onError(e.message ?: "Failed to start voice recognition.")
            }
        }
    }

    override fun stopListening() {
        runOnMain {
            stopListeningLocked()
            onRmsAmplitude?.invoke(0f)
        }
    }

    override fun speak(text: String, languageTag: String, onDone: () -> Unit) {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            onDone()
            return
        }
        runOnMain {
            val engine = tts
            if (engine == null || !ttsReady) {
                if (engine == null) initTtsLocked()
                pendingSpeech.addLast(PendingUtterance(cleanText, languageTag, onDone))
                return@runOnMain
            }
            speakLocked(engine, cleanText, languageTag, onDone)
        }
    }

    override fun stopSpeaking() {
        runOnMain {
            runCatching { tts?.stop() }
            val callbacks = utteranceCallbacks.values.toList()
            utteranceCallbacks.clear()
            pendingSpeech.clear()
            callbacks.forEach { it.invoke() }
        }
    }

    override fun shutdown() {
        runOnMain {
            destroyRecognizerLocked()
            pendingSpeech.clear()
            utteranceCallbacks.clear()
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            tts = null
            ttsReady = false
        }
    }

    /**
     * Checks whether offline STT and TTS language data are installed for [languageTag] (e.g., `en-IN` or `hi-IN`).
     */
    fun checkOfflineLanguageAvailability(
        languageTag: String,
        onResult: (OfflineLanguageAvailability) -> Unit
    ) {
        val locale = Locale.forLanguageTag(languageTag)
        val ttsOffline = checkTtsOffline(locale)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        ) {
            runOnMain {
                var checker: SpeechRecognizer? = null
                val callbackExecutor = Executors.newSingleThreadExecutor()
                try {
                    checker = SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                    }
                    checker.checkRecognitionSupport(
                        intent,
                        callbackExecutor,
                        object : RecognitionSupportCallback {
                            override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                                val installed = recognitionSupport.installedOnDeviceLanguages
                                val sttOffline = installed.any {
                                    it.equals(languageTag, ignoreCase = true) ||
                                        it.startsWith(locale.language, ignoreCase = true)
                                }
                                callbackExecutor.shutdown()
                                runOnMain { runCatching { checker?.destroy() } }
                                onResult(buildAvailabilityResult(languageTag, sttOffline, ttsOffline))
                            }

                            override fun onError(error: Int) {
                                callbackExecutor.shutdown()
                                runOnMain { runCatching { checker?.destroy() } }
                                onResult(buildAvailabilityResult(languageTag, false, ttsOffline))
                            }
                        }
                    )
                } catch (_: Exception) {
                    callbackExecutor.shutdown()
                    runCatching { checker?.destroy() }
                    onResult(buildAvailabilityResult(languageTag, false, ttsOffline))
                }
            }
        } else {
            val sttOffline = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
            onResult(buildAvailabilityResult(languageTag, sttOffline, ttsOffline))
        }
    }

    /**
     * Intent to open Android's system offline speech/TTS voice pack installer.
     */
    fun createInstallVoiceDataIntent(): Intent =
        Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    private fun buildAvailabilityResult(
        languageTag: String,
        sttOffline: Boolean,
        ttsOffline: Boolean
    ): OfflineLanguageAvailability {
        val missing = buildList {
            if (!sttOffline) add("offline speech recognition")
            if (!ttsOffline) add("offline voice output")
        }
        val hint = if (missing.isEmpty()) {
            "Offline $languageTag STT and TTS packs are ready."
        } else {
            "Missing ${missing.joinToString(" & ")} for $languageTag. Download OS offline speech data in System Settings or install an optional Voice Pack from Store."
        }
        return OfflineLanguageAvailability(
            languageTag = languageTag,
            sttAvailableOffline = sttOffline,
            ttsAvailableOffline = ttsOffline,
            shouldPromptDownload = missing.isNotEmpty(),
            hintMessage = hint
        )
    }

    private fun checkTtsOffline(locale: Locale): Boolean {
        val engine = tts ?: return false
        if (!ttsReady) return false
        val status = engine.isLanguageAvailable(locale)
        if (status < TextToSpeech.LANG_AVAILABLE) return false
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
        return if (voices.isEmpty()) {
            status >= TextToSpeech.LANG_COUNTRY_AVAILABLE
        } else {
            voices.any { voice ->
                !voice.isNetworkConnectionRequired &&
                    voice.locale.language.equals(locale.language, ignoreCase = true)
            }
        }
    }

    private fun createBestSpeechRecognizer(): SpeechRecognizer? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        ) {
            usingOnDeviceRecognizer = true
            runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext) }.getOrNull()
        } else {
            usingOnDeviceRecognizer = false
            runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
        }
    }

    private fun initTtsLocked() {
        if (tts != null) return
        tts = TextToSpeech(appContext) { status ->
            runOnMain {
                ttsReady = status == TextToSpeech.SUCCESS
                val engine = tts
                if (ttsReady && engine != null) {
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            val cb = utteranceId?.let { utteranceCallbacks.remove(it) }
                            cb?.invoke()
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            val cb = utteranceId?.let { utteranceCallbacks.remove(it) }
                            cb?.invoke()
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            val cb = utteranceId?.let { utteranceCallbacks.remove(it) }
                            cb?.invoke()
                        }
                    })
                    selectPreferredOfflineVoice(engine, "en-IN")
                    while (pendingSpeech.isNotEmpty()) {
                        val next = pendingSpeech.removeFirst()
                        speakLocked(engine, next.text, next.languageTag, next.onDone)
                    }
                } else {
                    while (pendingSpeech.isNotEmpty()) {
                        pendingSpeech.removeFirst().onDone.invoke()
                    }
                }
            }
        }
    }

    private fun speakLocked(engine: TextToSpeech, text: String, languageTag: String, onDone: () -> Unit) {
        selectPreferredOfflineVoice(engine, languageTag)
        val utteranceId = UUID.randomUUID().toString()
        utteranceCallbacks[utteranceId] = onDone
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result != TextToSpeech.SUCCESS) {
            utteranceCallbacks.remove(utteranceId)
            onDone()
        }
    }

    private fun selectPreferredOfflineVoice(engine: TextToSpeech, requestedTag: String) {
        val requestedLocale = Locale.forLanguageTag(requestedTag)
        val preferredLocales = listOf(
            requestedLocale,
            Locale("en", "IN"),
            Locale("hi", "IN"),
            Locale.getDefault()
        )

        val offlineVoices = runCatching { engine.voices }.getOrNull()
            .orEmpty()
            .filter { !it.isNetworkConnectionRequired }

        for (candidate in preferredLocales) {
            val exactVoice = offlineVoices.firstOrNull {
                it.locale.language.equals(candidate.language, ignoreCase = true) &&
                    it.locale.country.equals(candidate.country, ignoreCase = true)
            } ?: offlineVoices.firstOrNull {
                it.locale.language.equals(candidate.language, ignoreCase = true)
            }
            if (exactVoice != null) {
                engine.voice = exactVoice
                return
            }
        }
        val status = engine.isLanguageAvailable(requestedLocale)
        if (status >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = requestedLocale
        } else {
            engine.language = Locale("en", "IN")
        }
    }

    private fun stopListeningLocked() {
        runCatching { speechRecognizer?.stopListening() }
        destroyRecognizerLocked()
    }

    private fun destroyRecognizerLocked() {
        val rec = speechRecognizer
        speechRecognizer = null
        runCatching { rec?.cancel() }
        runCatching { rec?.destroy() }
    }

    private fun mapSpeechError(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Microphone audio error."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "Offline speech pack unavailable for this language."
        SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that — try again."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Listening timed out."
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
            "Requested offline language pack is not installed."
        else -> {
            Log.d(TAG, "SpeechRecognizer error code=$code (onDevice=$usingOnDeviceRecognizer)")
            "Voice recognition stopped (code $code)."
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private data class PendingUtterance(
        val text: String,
        val languageTag: String,
        val onDone: () -> Unit
    )

    companion object {
        private const val TAG = "AndroidOfflineVoice"
    }
}
