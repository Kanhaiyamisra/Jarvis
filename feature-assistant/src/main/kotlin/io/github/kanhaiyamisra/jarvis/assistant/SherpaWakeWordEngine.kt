package io.github.kanhaiyamisra.jarvis.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sqrt

data class WakeDetectionEvent(
    val phrase: String,
    val confidenceEstimate: Float,
    val timestampMs: Long,
    val audioSnippetPcm: ShortArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WakeDetectionEvent) return false
        return phrase == other.phrase &&
            confidenceEstimate == other.confidenceEstimate &&
            timestampMs == other.timestampMs &&
            audioSnippetPcm.contentEquals(other.audioSnippetPcm)
    }

    override fun hashCode(): Int {
        var result = phrase.hashCode()
        result = 31 * result + confidenceEstimate.hashCode()
        result = 31 * result + timestampMs.hashCode()
        result = 31 * result + audioSnippetPcm.contentHashCode()
        return result
    }
}

sealed interface WakeEngineStatus {
    data object Idle : WakeEngineStatus
    data object PreparingAssets : WakeEngineStatus
    data class Listening(val activePhrases: List<String>, val thresholds: KwsThresholds) : WakeEngineStatus
    data class PausedBatteryLow(val batteryPercent: Int) : WakeEngineStatus
    data object PausedPermissionMissing : WakeEngineStatus
    data object PausedMicYielded : WakeEngineStatus
    data class PausedNativeUnavailable(val reason: String) : WakeEngineStatus
    data class Error(val message: String) : WakeEngineStatus
}

/**
 * Always-on low-power offline wake-word engine powered by Sherpa-ONNX 2.0.4 Zipformer2 Gigaspeech 3.3M INT8.
 * Strictly zero LLM RAM usage: only the ~5.4 MB KWS assets run on CPU while listening.
 */
class SherpaWakeWordEngine(
    private val context: Context,
    private val secondPassVerifier: (suspend (WakeDetectionEvent) -> Boolean)? = null
) {
    private val appContext = context.applicationContext
    private val kwsDir = File(appContext.filesDir, KWS_DIR_NAME)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()

    private val _status = MutableStateFlow<WakeEngineStatus>(WakeEngineStatus.Idle)
    val status: StateFlow<WakeEngineStatus> = _status.asStateFlow()

    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()

    private val _detections = MutableSharedFlow<WakeDetectionEvent>(extraBufferCapacity = 8)
    val detections: SharedFlow<WakeDetectionEvent> = _detections.asSharedFlow()

    @Volatile
    private var currentConfig: KwsPhraseConfig = KwsPhraseConfig()

    @Volatile
    private var spotter: KeywordSpotter? = null

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var lastTriggerMs: Long = 0L

    private var captureJob: Job? = null

    suspend fun start(config: KwsPhraseConfig = currentConfig): Result<Unit> = lifecycleMutex.withLock {
        currentConfig = config
        if (!config.hasAnyPhraseEnabled) {
            stopInternal(WakeEngineStatus.Idle)
            return@withLock Result.success(Unit)
        }
        if (!hasRecordAudioPermission()) {
            stopInternal(WakeEngineStatus.PausedPermissionMissing)
            return@withLock Result.failure(SecurityException("RECORD_AUDIO permission not granted"))
        }

        stopInternal(WakeEngineStatus.PreparingAssets)

        return@withLock withContext(Dispatchers.IO) {
            try {
                val modelFiles = extractAssetsAtomically()
                val keywordsFile = writeKeywordsFile(config)
                val thresholds = KwsConfigBuilder.computeThresholds(config.sensitivity)

                val createdSpotter = createSpotter(modelFiles, keywordsFile, thresholds)
                spotter = createdSpotter

                val activePhrases = buildList {
                    if (config.heyJarvis) add(KwsPhraseConfig.PHRASE_HEY_JARVIS)
                    if (config.okayJarvis) add(KwsPhraseConfig.PHRASE_OKAY_JARVIS)
                    if (config.jarvis) add(KwsPhraseConfig.PHRASE_JARVIS)
                }

                val record = createAudioRecord()
                    ?: run {
                        releaseSpotterSafe()
                        val msg = "AudioRecord unavailable for 16 kHz mono PCM capture"
                        _status.value = WakeEngineStatus.Error(msg)
                        return@withContext Result.failure(IllegalStateException(msg))
                    }
                audioRecord = record
                record.startRecording()

                _status.value = WakeEngineStatus.Listening(activePhrases, thresholds)
                captureJob = scope.launch {
                    runCaptureLoop(createdSpotter, record, thresholds)
                }
                Result.success(Unit)
            } catch (e: UnsatisfiedLinkError) {
                releaseAllNativeSafe()
                val msg = "Sherpa-ONNX native library unavailable (${e.message ?: "missing libsherpa-onnx-jni.so"})"
                Log.w(TAG, msg)
                _status.value = WakeEngineStatus.PausedNativeUnavailable(msg)
                Result.failure(e)
            } catch (e: Exception) {
                releaseAllNativeSafe()
                val msg = e.message ?: "Failed to start wake-word engine"
                Log.e(TAG, msg, e)
                _status.value = WakeEngineStatus.Error(msg)
                Result.failure(e)
            }
        }
    }

    suspend fun updateConfig(config: KwsPhraseConfig): Result<Unit> {
        val wasListening = status.value is WakeEngineStatus.Listening || status.value is WakeEngineStatus.PreparingAssets
        currentConfig = config
        return if (wasListening) {
            start(config)
        } else {
            runCatching {
                kwsDir.mkdirs()
                writeKeywordsFile(config)
            }.map { }
        }
    }

    suspend fun stop(nextStatus: WakeEngineStatus = WakeEngineStatus.Idle) = lifecycleMutex.withLock {
        stopInternal(nextStatus)
    }

    fun release() {
        val job = captureJob
        captureJob = null
        job?.cancel()
        releaseAllNativeSafe()
        _amplitude.value = 0f
        _status.value = WakeEngineStatus.Idle
        scope.cancel()
    }

    private suspend fun stopInternal(nextStatus: WakeEngineStatus) {
        val job = captureJob
        captureJob = null
        job?.cancel()
        if (job != null) {
            runCatching { job.join() }
        }
        releaseAllNativeSafe()
        _amplitude.value = 0f
        _status.value = nextStatus
    }

    private suspend fun runCaptureLoop(
        activeSpotter: KeywordSpotter,
        record: AudioRecord,
        thresholds: KwsThresholds
    ) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var stream: OnlineStream? = null
        val pcmBuffer = ShortArray(CHUNK_SAMPLES)
        val floatBuffer = FloatArray(CHUNK_SAMPLES)
        val ringBuffer = ShortArray(SNIPPET_SAMPLES)
        var ringWritePos = 0
        var ringFilled = 0

        try {
            stream = activeSpotter.createStream("")
            while (scope.isActive && captureJob?.isActive == true) {
                val readCount = record.read(pcmBuffer, 0, pcmBuffer.size, AudioRecord.READ_BLOCKING)
                if (readCount <= 0) continue

                var sumSq = 0.0
                for (i in 0 until readCount) {
                    val sample = pcmBuffer[i]
                    val normalized = sample / 32768f
                    floatBuffer[i] = normalized
                    sumSq += normalized * normalized

                    ringBuffer[ringWritePos] = sample
                    ringWritePos = (ringWritePos + 1) % ringBuffer.size
                    if (ringFilled < ringBuffer.size) ringFilled++
                }

                val rms = sqrt(sumSq / readCount).toFloat()
                // Scale voice-range RMS smoothly into 0f..1f for animated calibration ring
                _amplitude.value = ((rms * 6.5f)).coerceIn(0f, 1f)

                val chunkForSpotter = if (readCount == floatBuffer.size) {
                    floatBuffer
                } else {
                    floatBuffer.copyOf(readCount)
                }

                stream.acceptWaveform(samples = chunkForSpotter, sampleRate = SAMPLE_RATE_HZ)
                while (activeSpotter.isReady(stream)) {
                    activeSpotter.decode(stream)
                }

                val result = activeSpotter.getResult(stream)
                val rawKeyword = result.keyword
                if (rawKeyword.isNotBlank()) {
                    val now = System.currentTimeMillis()
                    activeSpotter.reset(stream)

                    val meetsEnergyGate = rms >= MIN_DETECTION_RMS || hasRecentEnergy(ringBuffer, ringWritePos, ringFilled)
                    val cooldownElapsed = (now - lastTriggerMs) >= COOLDOWN_MS
                    if (meetsEnergyGate && cooldownElapsed) {
                        val snippet = copyOrderedRing(ringBuffer, ringWritePos, ringFilled)
                        val phrase = KwsConfigBuilder.decodePhraseLabel(rawKeyword)
                        val confidence = estimateConfidence(phrase, thresholds, snippet)
                        val event = WakeDetectionEvent(
                            phrase = phrase,
                            confidenceEstimate = confidence,
                            timestampMs = now,
                            audioSnippetPcm = snippet
                        )

                        val verifier = secondPassVerifier
                        val verified = if (currentConfig.secondPassVerify && verifier != null) {
                            runCatching { verifier(event) }.getOrDefault(true)
                        } else {
                            true
                        }

                        if (verified) {
                            lastTriggerMs = now
                            _detections.tryEmit(event)
                        }
                    }
                }
            }
        } catch (_: CancellationException) {
            // Normal shutdown path
        } catch (e: Exception) {
            Log.e(TAG, "Wake-word capture loop error", e)
            _status.value = WakeEngineStatus.Error(e.message ?: "Microphone capture interrupted")
        } finally {
            runCatching { stream?.release() }
            _amplitude.value = 0f
        }
    }

    private fun hasRecentEnergy(ring: ShortArray, writePos: Int, filled: Int): Boolean {
        val window = minOf(filled, SAMPLE_RATE_HZ / 2)
        if (window <= 0) return false
        var sumSq = 0.0
        for (i in 1..window) {
            val idx = (writePos - i + ring.size) % ring.size
            val s = ring[idx] / 32768.0
            sumSq += s * s
        }
        return sqrt(sumSq / window).toFloat() >= MIN_DETECTION_RMS
    }

    private fun copyOrderedRing(ring: ShortArray, writePos: Int, filled: Int): ShortArray {
        val out = ShortArray(filled)
        if (filled == 0) return out
        val start = if (filled < ring.size) 0 else writePos
        for (i in 0 until filled) {
            out[i] = ring[(start + i) % ring.size]
        }
        return out
    }

    private fun estimateConfidence(phrase: String, thresholds: KwsThresholds, snippet: ShortArray): Float {
        if (snippet.isEmpty()) return 0.72f
        val recentLen = minOf(snippet.size, SAMPLE_RATE_HZ)
        var peak = 0
        var sumSq = 0.0
        val start = snippet.size - recentLen
        for (i in start until snippet.size) {
            val v = snippet[i].toInt()
            val absV = if (v < 0) -v else v
            if (absV > peak) peak = absV
            val n = v / 32768.0
            sumSq += n * n
        }
        val rms = sqrt(sumSq / recentLen).toFloat()
        val snrBoost = (rms * 1.4f + (peak / 32768f) * 0.12f).coerceIn(0f, 0.24f)
        val phraseFactor = if (phrase == KwsPhraseConfig.PHRASE_JARVIS) 0.66f else 0.74f
        val thresholdFactor = ((thresholds.baseThreshold - 0.12f) * 0.15f).coerceIn(0f, 0.06f)
        return (phraseFactor + snrBoost + thresholdFactor).coerceIn(0.55f, 0.99f)
    }

    private fun createSpotter(
        files: KwsModelFiles,
        keywordsFile: File,
        thresholds: KwsThresholds
    ): KeywordSpotter {
        val featConfig = FeatureConfig(
            sampleRate = SAMPLE_RATE_HZ,
            featureDim = 80,
            dither = 0f
        )
        val transducerConfig = OnlineTransducerModelConfig(
            encoder = files.encoder.absolutePath,
            decoder = files.decoder.absolutePath,
            joiner = files.joiner.absolutePath
        )
        val modelConfig = OnlineModelConfig(
            transducer = transducerConfig,
            tokens = files.tokens.absolutePath,
            numThreads = 1,
            debug = false,
            provider = "cpu",
            modelType = "zipformer2",
            modelingUnit = "bpe",
            bpeVocab = files.bpeModel.absolutePath
        )
        val config = KeywordSpotterConfig(
            featConfig = featConfig,
            modelConfig = modelConfig,
            maxActivePaths = 4,
            keywordsFile = keywordsFile.absolutePath,
            keywordsScore = thresholds.boostScore,
            keywordsThreshold = thresholds.baseThreshold,
            numTrailingBlanks = 2
        )
        return KeywordSpotter(assetManager = null, config = config)
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null
        val bufferSize = maxOf(minBuf * 2, CHUNK_SAMPLES * 4)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )
        return if (record.state == AudioRecord.STATE_INITIALIZED) {
            record
        } else {
            runCatching { record.release() }
            null
        }
    }

    private fun extractAssetsAtomically(): KwsModelFiles {
        kwsDir.mkdirs()
        val files = ASSET_FILE_NAMES.associateWith { name ->
            val target = File(kwsDir, name)
            val assetPath = "$ASSET_FOLDER/$name"
            val assetLength = getAssetSizeOrMinusOne(assetPath)
            val upToDate = target.exists() && target.length() > 0L && (assetLength < 0L || target.length() == assetLength)
            if (!upToDate) {
                val tmp = File(kwsDir, "$name.tmp")
                appContext.assets.open(assetPath).use { input ->
                    FileOutputStream(tmp).use { output ->
                        input.copyTo(output, bufferSize = 32 * 1024)
                        output.fd.sync()
                    }
                }
                if (target.exists() && !target.delete()) {
                    throw IllegalStateException("Could not replace existing KWS asset: ${target.name}")
                }
                if (!tmp.renameTo(target)) {
                    throw IllegalStateException("Atomic rename failed for KWS asset: ${target.name}")
                }
            }
            target
        }

        return KwsModelFiles(
            encoder = files.getValue(ENCODER_FILE),
            decoder = files.getValue(DECODER_FILE),
            joiner = files.getValue(JOINER_FILE),
            tokens = files.getValue(TOKENS_FILE),
            bpeModel = files.getValue(BPE_FILE)
        )
    }

    private fun getAssetSizeOrMinusOne(assetPath: String): Long =
        runCatching {
            appContext.assets.openFd(assetPath).use { it.length }
        }.getOrDefault(-1L)

    private fun writeKeywordsFile(config: KwsPhraseConfig): File {
        kwsDir.mkdirs()
        val content = KwsConfigBuilder.buildKeywordsFileContent(config)
        val tmp = File(kwsDir, "keywords.txt.tmp")
        val target = File(kwsDir, "keywords.txt")
        tmp.writeText(content, Charsets.UTF_8)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
        return target
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun releaseSpotterSafe() {
        val s = spotter
        spotter = null
        runCatching { s?.release() }
    }

    private fun releaseAllNativeSafe() {
        val rec = audioRecord
        audioRecord = null
        runCatching {
            if (rec?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                rec.stop()
            }
        }
        runCatching { rec?.release() }
        releaseSpotterSafe()
    }

    private data class KwsModelFiles(
        val encoder: File,
        val decoder: File,
        val joiner: File,
        val tokens: File,
        val bpeModel: File
    )

    companion object {
        private const val TAG = "SherpaWakeWordEngine"
        private const val ASSET_FOLDER = "kws"
        private const val KWS_DIR_NAME = "kws"

        const val SAMPLE_RATE_HZ = 16_000
        private const val CHUNK_SAMPLES = 1_600 // 100 ms per read
        private const val SNIPPET_SAMPLES = SAMPLE_RATE_HZ * 2 // 2.0 s rolling ring buffer
        private const val COOLDOWN_MS = 2_500L
        private const val MIN_DETECTION_RMS = 0.0045f

        const val ENCODER_FILE = "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
        const val DECODER_FILE = "decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
        const val JOINER_FILE = "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
        const val TOKENS_FILE = "tokens.txt"
        const val BPE_FILE = "bpe.model"

        private val ASSET_FILE_NAMES = listOf(
            ENCODER_FILE,
            DECODER_FILE,
            JOINER_FILE,
            TOKENS_FILE,
            BPE_FILE
        )
    }
}
