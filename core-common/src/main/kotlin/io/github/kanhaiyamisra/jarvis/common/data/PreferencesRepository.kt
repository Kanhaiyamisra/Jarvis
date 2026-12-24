package io.github.kanhaiyamisra.jarvis.common.data

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import io.github.kanhaiyamisra.jarvis.common.model.AppMode
import io.github.kanhaiyamisra.jarvis.common.model.CloudProviderType
import io.github.kanhaiyamisra.jarvis.common.model.ImageMaxResolution
import io.github.kanhaiyamisra.jarvis.common.model.InstalledModel
import io.github.kanhaiyamisra.jarvis.common.model.JarvisPreferences
import io.github.kanhaiyamisra.jarvis.common.model.Qwen4bVariant
import io.github.kanhaiyamisra.jarvis.hardware.BackendMode
import io.github.kanhaiyamisra.jarvis.hardware.KvCacheQuant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.jarvisDataStore: DataStore<Preferences> by preferencesDataStore(name = "jarvis_prefs")

class PreferencesRepository(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val USER_NAME = stringPreferencesKey("user_name")
        val LANGUAGE = stringPreferencesKey("language")
        val GOALS = stringSetPreferencesKey("goals")
        val STACK = stringSetPreferencesKey("coding_stack")
        val TONE = stringPreferencesKey("assistant_tone")
        val APP_MODE = stringPreferencesKey("app_mode")
        val BACKEND_MODE = stringPreferencesKey("backend_mode")
        val KV_QUANT = stringPreferencesKey("kv_quant")
        val DISK_KV_ENABLED = booleanPreferencesKey("disk_kv_enabled")
        val CUSTOM_CONTEXT_TOKENS = intPreferencesKey("custom_context_tokens")
        val WEB_SEARCH_ENABLED = booleanPreferencesKey("web_search_enabled")
        val OFFLINE_ONLY = booleanPreferencesKey("offline_only")
        val CUSTOM_SEARXNG_URL = stringPreferencesKey("custom_searxng_url")
        val DEEP_THINK = booleanPreferencesKey("deep_think")
        val VISION_ENABLED = booleanPreferencesKey("vision_enabled")
        val QWEN4B_VARIANT = stringPreferencesKey("qwen4b_variant")
        val IMG_MAX_RES = intPreferencesKey("img_max_res")
        val IMG_JPEG_QUALITY = intPreferencesKey("img_jpeg_quality")
        val ACTIVE_CODING_MODEL = stringPreferencesKey("active_coding_model")
        val ACTIVE_ASSISTANT_MODEL = stringPreferencesKey("active_assistant_model")
        val ACTIVE_CLOUD_PROVIDER = stringPreferencesKey("active_cloud_provider")
        val CLOUD_CUSTOM_URL = stringPreferencesKey("cloud_custom_url")
        val CLOUD_MODEL_ID = stringPreferencesKey("cloud_model_id")
        val WAKE_HEY = booleanPreferencesKey("wake_hey_jarvis")
        val WAKE_OKAY = booleanPreferencesKey("wake_okay_jarvis")
        val WAKE_SINGLE = booleanPreferencesKey("wake_jarvis_single")
        val WAKE_SENSITIVITY = floatPreferencesKey("wake_sensitivity")
        val WAKE_SECOND_PASS = booleanPreferencesKey("wake_second_pass")
        val TIER2_A11Y = booleanPreferencesKey("tier2_accessibility")
        val VOICE_STT = stringPreferencesKey("voice_stt_engine")
        val VOICE_TTS = stringPreferencesKey("voice_tts_engine")
        val ACTIVE_PROJECT = stringPreferencesKey("active_project_id")
        val SAF_FOLDER_URI = stringPreferencesKey("saf_folder_uri")
        val INSTALLED_MODELS_JSON = stringPreferencesKey("installed_models_json")
        val INSTALLED_VOICE_PACKS = stringSetPreferencesKey("installed_voice_packs")
        val VISION_DISABLED_IDS = stringSetPreferencesKey("vision_disabled_model_ids")
        val TUNED_DECODE_THREADS = intPreferencesKey("tuned_decode_threads")
        val TUNED_BATCH_THREADS = intPreferencesKey("tuned_batch_threads")
        val TUNED_UBATCH_SIZE = intPreferencesKey("tuned_ubatch_size")
        val LAST_BENCH_SUMMARY = stringPreferencesKey("last_bench_summary")
        val PI_APPROVAL_MODE = booleanPreferencesKey("pi_approval_mode")
    }

    val preferencesFlow: Flow<JarvisPreferences> = context.jarvisDataStore.data.map { p ->
        JarvisPreferences(
            themeMode = p[Keys.THEME_MODE] ?: "SYSTEM",
            onboardingCompleted = p[Keys.ONBOARDING_DONE] ?: false,
            userName = p[Keys.USER_NAME] ?: "",
            language = p[Keys.LANGUAGE] ?: "English",
            goals = p[Keys.GOALS] ?: setOf("Daily Assistant", "Web Dev"),
            codingStack = p[Keys.STACK] ?: setOf("Python", "JavaScript"),
            assistantTone = p[Keys.TONE] ?: "Calm & Concise",
            appMode = enumOrDefault(p[Keys.APP_MODE], AppMode.ASSISTANT),
            backendMode = enumOrDefault(p[Keys.BACKEND_MODE], BackendMode.AUTO_CPU),
            kvQuant = enumOrDefault(p[Keys.KV_QUANT], KvCacheQuant.Q4_0),
            diskKvEnabled = p[Keys.DISK_KV_ENABLED] ?: true,
            customContextTokens = p[Keys.CUSTOM_CONTEXT_TOKENS]?.takeIf { it > 0 },
            webSearchEnabled = p[Keys.WEB_SEARCH_ENABLED] ?: true,
            offlineOnlyMode = p[Keys.OFFLINE_ONLY] ?: false,
            customSearxngUrl = p[Keys.CUSTOM_SEARXNG_URL] ?: "",
            deepThinkEnabled = p[Keys.DEEP_THINK] ?: false,
            visionEnabled = p[Keys.VISION_ENABLED] ?: true,
            qwen4bVariant = enumOrDefault(p[Keys.QWEN4B_VARIANT], Qwen4bVariant.MTP_SPEED),
            imageMaxResolution = ImageMaxResolution.entries.firstOrNull {
                it.maxPixels == (p[Keys.IMG_MAX_RES] ?: 768)
            } ?: ImageMaxResolution.PX_768,
            imageJpegQuality = p[Keys.IMG_JPEG_QUALITY] ?: 75,
            activeCodingModelId = p[Keys.ACTIVE_CODING_MODEL] ?: "",
            activeAssistantModelId = p[Keys.ACTIVE_ASSISTANT_MODEL] ?: "",
            activeCloudProvider = enumOrDefault(p[Keys.ACTIVE_CLOUD_PROVIDER], CloudProviderType.LOCAL),
            cloudCustomBaseUrl = p[Keys.CLOUD_CUSTOM_URL] ?: "",
            cloudModelId = p[Keys.CLOUD_MODEL_ID] ?: "",
            wakeHeyJarvis = p[Keys.WAKE_HEY] ?: true,
            wakeOkayJarvis = p[Keys.WAKE_OKAY] ?: true,
            wakeJarvis = p[Keys.WAKE_SINGLE] ?: false,
            wakeSensitivity = p[Keys.WAKE_SENSITIVITY] ?: 0.65f,
            wakeSecondPassVerify = p[Keys.WAKE_SECOND_PASS] ?: true,
            tier2AccessibilityEnabled = p[Keys.TIER2_A11Y] ?: false,
            voiceSttEngine = p[Keys.VOICE_STT] ?: "builtin",
            voiceTtsEngine = p[Keys.VOICE_TTS] ?: "builtin",
            activeProjectId = p[Keys.ACTIVE_PROJECT] ?: "default-workspace",
            safFolderUri = p[Keys.SAF_FOLDER_URI] ?: "",
            visionDisabledModelIds = p[Keys.VISION_DISABLED_IDS] ?: emptySet(),
            tunedDecodeThreads = p[Keys.TUNED_DECODE_THREADS] ?: 0,
            tunedBatchThreads = p[Keys.TUNED_BATCH_THREADS] ?: 0,
            tunedUbatchSize = p[Keys.TUNED_UBATCH_SIZE] ?: 256,
            lastBenchSummary = p[Keys.LAST_BENCH_SUMMARY] ?: "",
            piApprovalMode = p[Keys.PI_APPROVAL_MODE] ?: false
        )
    }

    val installedModelsFlow: Flow<List<InstalledModel>> = context.jarvisDataStore.data.map { p ->
        val raw = p[Keys.INSTALLED_MODELS_JSON].orEmpty()
        if (raw.isBlank()) emptyList()
        else runCatching { json.decodeFromString<List<InstalledModel>>(raw) }.getOrDefault(emptyList())
    }

    val installedVoicePacksFlow: Flow<Set<String>> = context.jarvisDataStore.data.map { p ->
        p[Keys.INSTALLED_VOICE_PACKS] ?: emptySet()
    }

    suspend fun update(transform: (MutablePrefsEditor) -> Unit) {
        context.jarvisDataStore.edit { prefs ->
            transform(MutablePrefsEditor(prefs))
        }
    }

    suspend fun upsertInstalledModel(model: InstalledModel) {
        context.jarvisDataStore.edit { prefs ->
            val current = prefs[Keys.INSTALLED_MODELS_JSON].orEmpty()
                .takeIf { it.isNotBlank() }
                ?.let { runCatching { json.decodeFromString<List<InstalledModel>>(it) }.getOrDefault(emptyList()) }
                ?: emptyList()
            val updated = current.filterNot { it.id == model.id } + model
            prefs[Keys.INSTALLED_MODELS_JSON] = json.encodeToString(updated)
        }
    }

    suspend fun removeInstalledModel(modelId: String) {
        context.jarvisDataStore.edit { prefs ->
            val current = prefs[Keys.INSTALLED_MODELS_JSON].orEmpty()
                .takeIf { it.isNotBlank() }
                ?.let { runCatching { json.decodeFromString<List<InstalledModel>>(it) }.getOrDefault(emptyList()) }
                ?: emptyList()
            val updated = current.filterNot { it.id == modelId }
            prefs[Keys.INSTALLED_MODELS_JSON] = json.encodeToString(updated)
            if (prefs[Keys.ACTIVE_CODING_MODEL] == modelId) prefs.remove(Keys.ACTIVE_CODING_MODEL)
            if (prefs[Keys.ACTIVE_ASSISTANT_MODEL] == modelId) prefs.remove(Keys.ACTIVE_ASSISTANT_MODEL)
        }
    }

    suspend fun markVoicePackInstalled(packId: String, installed: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            val set = (prefs[Keys.INSTALLED_VOICE_PACKS] ?: emptySet()).toMutableSet()
            if (installed) set += packId else set -= packId
            prefs[Keys.INSTALLED_VOICE_PACKS] = set
        }
    }

    inner class MutablePrefsEditor(private val p: androidx.datastore.preferences.core.MutablePreferences) {
        fun themeMode(v: String) { p[Keys.THEME_MODE] = v }
        fun onboardingCompleted(v: Boolean) { p[Keys.ONBOARDING_DONE] = v }
        fun userName(v: String) { p[Keys.USER_NAME] = v }
        fun language(v: String) { p[Keys.LANGUAGE] = v }
        fun goals(v: Set<String>) { p[Keys.GOALS] = v }
        fun codingStack(v: Set<String>) { p[Keys.STACK] = v }
        fun assistantTone(v: String) { p[Keys.TONE] = v }
        fun appMode(v: AppMode) { p[Keys.APP_MODE] = v.name }
        fun backendMode(v: BackendMode) { p[Keys.BACKEND_MODE] = v.name }
        fun kvQuant(v: KvCacheQuant) { p[Keys.KV_QUANT] = v.name }
        fun diskKvEnabled(v: Boolean) { p[Keys.DISK_KV_ENABLED] = v }
        fun customContextTokens(v: Int?) {
            if (v == null || v <= 0) p.remove(Keys.CUSTOM_CONTEXT_TOKENS)
            else p[Keys.CUSTOM_CONTEXT_TOKENS] = v
        }
        fun webSearchEnabled(v: Boolean) { p[Keys.WEB_SEARCH_ENABLED] = v }
        fun offlineOnlyMode(v: Boolean) { p[Keys.OFFLINE_ONLY] = v }
        fun customSearxngUrl(v: String) { p[Keys.CUSTOM_SEARXNG_URL] = v }
        fun deepThinkEnabled(v: Boolean) { p[Keys.DEEP_THINK] = v }
        fun visionEnabled(v: Boolean) { p[Keys.VISION_ENABLED] = v }
        fun qwen4bVariant(v: Qwen4bVariant) { p[Keys.QWEN4B_VARIANT] = v.name }
        fun imageMaxResolution(v: ImageMaxResolution) { p[Keys.IMG_MAX_RES] = v.maxPixels }
        fun imageJpegQuality(v: Int) { p[Keys.IMG_JPEG_QUALITY] = v.coerceIn(40, 100) }
        fun activeCodingModelId(v: String) { p[Keys.ACTIVE_CODING_MODEL] = v }
        fun activeAssistantModelId(v: String) { p[Keys.ACTIVE_ASSISTANT_MODEL] = v }
        fun activeCloudProvider(v: CloudProviderType) { p[Keys.ACTIVE_CLOUD_PROVIDER] = v.name }
        fun cloudCustomBaseUrl(v: String) { p[Keys.CLOUD_CUSTOM_URL] = v }
        fun cloudModelId(v: String) { p[Keys.CLOUD_MODEL_ID] = v }
        fun wakeHeyJarvis(v: Boolean) { p[Keys.WAKE_HEY] = v }
        fun wakeOkayJarvis(v: Boolean) { p[Keys.WAKE_OKAY] = v }
        fun wakeJarvis(v: Boolean) { p[Keys.WAKE_SINGLE] = v }
        fun wakeSensitivity(v: Float) { p[Keys.WAKE_SENSITIVITY] = v.coerceIn(0.1f, 0.99f) }
        fun wakeSecondPassVerify(v: Boolean) { p[Keys.WAKE_SECOND_PASS] = v }
        fun tier2AccessibilityEnabled(v: Boolean) { p[Keys.TIER2_A11Y] = v }
        fun voiceSttEngine(v: String) { p[Keys.VOICE_STT] = v }
        fun voiceTtsEngine(v: String) { p[Keys.VOICE_TTS] = v }
        fun activeProjectId(v: String) { p[Keys.ACTIVE_PROJECT] = v }
        fun safFolderUri(v: String) { p[Keys.SAF_FOLDER_URI] = v }
        fun visionDisabledModelIds(v: Set<String>) { p[Keys.VISION_DISABLED_IDS] = v }
        fun setModelVisionDisabled(modelId: String, disabled: Boolean) {
            val cur = (p[Keys.VISION_DISABLED_IDS] ?: emptySet()).toMutableSet()
            if (disabled) cur += modelId else cur -= modelId
            p[Keys.VISION_DISABLED_IDS] = cur
        }
        fun tunedDecodeThreads(v: Int) { p[Keys.TUNED_DECODE_THREADS] = v.coerceAtLeast(0) }
        fun tunedBatchThreads(v: Int) { p[Keys.TUNED_BATCH_THREADS] = v.coerceAtLeast(0) }
        fun tunedUbatchSize(v: Int) { p[Keys.TUNED_UBATCH_SIZE] = v.coerceIn(64, 1024) }
        fun lastBenchSummary(v: String) { p[Keys.LAST_BENCH_SUMMARY] = v }
        fun piApprovalMode(v: Boolean) { p[Keys.PI_APPROVAL_MODE] = v }
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T =
        raw?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: default
}

/**
 * Keystore-backed encrypted API key storage for optional Cloud providers.
 * Keys never leave the device except when calling the user's selected provider endpoint.
 */
class SecureApiKeyStore(context: Context) {

    @Suppress("DEPRECATION")
    private val prefs: SharedPreferences = runCatching {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "jarvis_secure_keys",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }.getOrElse {
        // Fallback only if Keystore hardware provider throws on unusual emulators
        context.getSharedPreferences("jarvis_secure_keys_fallback", Context.MODE_PRIVATE)
    }

    fun getKey(provider: CloudProviderType): String =
        prefs.getString("key_${provider.name}", "").orEmpty()

    fun setKey(provider: CloudProviderType, key: String) {
        if (key.isBlank()) prefs.edit().remove("key_${provider.name}").apply()
        else prefs.edit().putString("key_${provider.name}", key.trim()).apply()
    }

    fun hasKey(provider: CloudProviderType): Boolean = getKey(provider).isNotBlank()
}
