package io.github.kanhaiyamisra.jarvis.workspace

import io.github.kanhaiyamisra.jarvis.common.model.CloudProviderType
import io.github.kanhaiyamisra.jarvis.common.model.JarvisPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Generates Pi v1.11.0 `~/.pi/agent/models.json` and project-root `AGENTS.md`
 * aligned with `JarvisPreferences` (local llama-server or configured cloud provider).
 */
object PiModelsConfigWriter {

    const val LOCAL_PROVIDER_ID = "jarvis-local"
    const val LOCAL_API_KEY_PLACEHOLDER = "jarvis-local-unused"
    const val CUSTOM_API_KEY_ENV = "JARVIS_CUSTOM_API_KEY"
    const val MODELS_SCHEMA_URL = "https://pi.dev/schemas/models.schema.json"

    private val prettyJson = Json { prettyPrint = true }

    fun piProviderIdFor(provider: CloudProviderType): String = when (provider) {
        CloudProviderType.LOCAL -> LOCAL_PROVIDER_ID
        CloudProviderType.OPENAI -> "openai"
        CloudProviderType.ANTHROPIC -> "anthropic"
        CloudProviderType.GEMINI -> "google"
        CloudProviderType.OPENROUTER -> "openrouter"
        CloudProviderType.CUSTOM -> "custom"
    }

    fun apiKeyEnvVarFor(provider: CloudProviderType): String? = when (provider) {
        CloudProviderType.LOCAL -> null
        CloudProviderType.OPENAI -> "OPENAI_API_KEY"
        CloudProviderType.ANTHROPIC -> "ANTHROPIC_API_KEY"
        CloudProviderType.GEMINI -> "GEMINI_API_KEY"
        CloudProviderType.OPENROUTER -> "OPENROUTER_API_KEY"
        CloudProviderType.CUSTOM -> CUSTOM_API_KEY_ENV
    }

    /**
     * Resolves the active Pi model target from Jarvis preferences and runtime port/context.
     */
    fun resolveTarget(
        preferences: JarvisPreferences,
        localServerPort: Int = 18080,
        localModelId: String = "local",
        localContextTokens: Int = 4096,
        localSupportsVision: Boolean = preferences.visionEnabled
    ): PiModelTarget {
        val provider = preferences.activeCloudProvider
        if (provider == CloudProviderType.LOCAL) {
            val ctx = localContextTokens.coerceAtLeast(512)
            return PiModelTarget(
                providerId = LOCAL_PROVIDER_ID,
                modelId = localModelId.ifBlank { "local" },
                providerType = CloudProviderType.LOCAL,
                baseUrl = "http://127.0.0.1:$localServerPort/v1",
                api = CloudProviderType.LOCAL.piApi,
                apiKeyEnvVar = null,
                supportsVision = localSupportsVision,
                contextWindow = ctx,
                maxTokens = (ctx / 4).coerceIn(512, 4096)
            )
        }

        val resolvedBaseUrl = if (provider == CloudProviderType.CUSTOM) {
            preferences.cloudCustomBaseUrl.trim().trimEnd('/')
        } else {
            provider.defaultBaseUrl.trimEnd('/')
        }
        val resolvedModel = preferences.cloudModelId.trim().ifBlank { provider.defaultModel }
        val cloudCtx = preferences.customContextTokens?.takeIf { it > 0 } ?: 128000
        return PiModelTarget(
            providerId = piProviderIdFor(provider),
            modelId = resolvedModel,
            providerType = provider,
            baseUrl = resolvedBaseUrl,
            api = provider.piApi,
            apiKeyEnvVar = apiKeyEnvVarFor(provider),
            supportsVision = preferences.visionEnabled,
            contextWindow = cloudCtx,
            maxTokens = 8192
        )
    }

    /**
     * Builds Pi v1.11.0 compliant `models.json` payload.
     * Cloud API keys are referenced via `$ENV_VAR` so secrets are never persisted in plaintext JSON.
     */
    fun buildModelsConfigJson(
        target: PiModelTarget,
        localServerPort: Int = 18080,
        localModelId: String = "local",
        localContextTokens: Int = 4096,
        localSupportsVision: Boolean = target.supportsVision,
        reasoningEnabled: Boolean = false
    ): String {
        val localCtx = if (target.providerType == CloudProviderType.LOCAL) {
            target.contextWindow
        } else {
            localContextTokens.coerceAtLeast(512)
        }
        val localMaxTokens = (localCtx / 4).coerceIn(512, 4096)
        val localEffectiveModelId = if (target.providerType == CloudProviderType.LOCAL) {
            target.modelId
        } else {
            localModelId.ifBlank { "local" }
        }
        val localVision = if (target.providerType == CloudProviderType.LOCAL) {
            target.supportsVision
        } else {
            localSupportsVision
        }

        val root: JsonObject = buildJsonObject {
            put("\$schema", MODELS_SCHEMA_URL)
            put("providers", buildJsonObject {
                put(LOCAL_PROVIDER_ID, buildJsonObject {
                    put("name", "Jarvis Local (llama.cpp)")
                    put("baseUrl", "http://127.0.0.1:$localServerPort/v1")
                    put("api", CloudProviderType.LOCAL.piApi)
                    put("apiKey", LOCAL_API_KEY_PLACEHOLDER)
                    put("authHeader", false)
                    put("compat", buildJsonObject {
                        put("supportsStore", false)
                        put("supportsDeveloperRole", false)
                        put("supportsReasoningEffort", false)
                        put("supportsUsageInStreaming", true)
                        put("maxTokensField", "max_tokens")
                    })
                    put("models", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "chat")
                            put("id", localEffectiveModelId)
                            put("name", "Jarvis Local ($localEffectiveModelId)")
                            put("input", buildJsonArray {
                                add(kotlinx.serialization.json.JsonPrimitive("text"))
                                if (localVision) {
                                    add(kotlinx.serialization.json.JsonPrimitive("image"))
                                }
                            })
                            put("reasoning", reasoningEnabled)
                            put("contextWindow", localCtx)
                            put("maxTokens", localMaxTokens)
                            put("cost", buildJsonObject {
                                put("input", 0)
                                put("output", 0)
                                put("cacheRead", 0)
                                put("cacheWrite", 0)
                            })
                        })
                    })
                })

                if (target.providerType != CloudProviderType.LOCAL && target.baseUrl.isNotBlank()) {
                    put(target.providerId, buildJsonObject {
                        put("name", target.providerType.displayName)
                        put("baseUrl", target.baseUrl)
                        put("api", target.api)
                        target.apiKeyEnvVar?.let { envName ->
                            put("apiKey", "$$envName")
                        }
                        if (target.api == "openai-completions") {
                            put("authHeader", true)
                        }
                        put("models", buildJsonArray {
                            add(buildJsonObject {
                                put("type", "chat")
                                put("id", target.modelId)
                                put("name", "${target.providerType.displayName} ${target.modelId}")
                                put("input", buildJsonArray {
                                    add(kotlinx.serialization.json.JsonPrimitive("text"))
                                    if (target.supportsVision) {
                                        add(kotlinx.serialization.json.JsonPrimitive("image"))
                                    }
                                })
                                put("reasoning", reasoningEnabled)
                                put("contextWindow", target.contextWindow)
                                put("maxTokens", target.maxTokens)
                                put("cost", buildJsonObject {
                                    put("input", 0)
                                    put("output", 0)
                                    put("cacheRead", 0)
                                    put("cacheWrite", 0)
                                })
                            })
                        })
                    })
                }
            })
        }

        return prettyJson.encodeToString(JsonObject.serializer(), root) + "\n"
    }

    /**
     * Writes `<agentDir>/models.json` atomically.
     */
    fun writeModelsConfig(
        agentDir: File,
        preferences: JarvisPreferences,
        localServerPort: Int = 18080,
        localModelId: String = "local",
        localContextTokens: Int = 4096,
        localSupportsVision: Boolean = preferences.visionEnabled
    ): Pair<File, PiModelTarget> {
        agentDir.mkdirs()
        val target = resolveTarget(
            preferences = preferences,
            localServerPort = localServerPort,
            localModelId = localModelId,
            localContextTokens = localContextTokens,
            localSupportsVision = localSupportsVision
        )
        val content = buildModelsConfigJson(
            target = target,
            localServerPort = localServerPort,
            localModelId = localModelId,
            localContextTokens = localContextTokens,
            localSupportsVision = localSupportsVision,
            reasoningEnabled = preferences.deepThinkEnabled
        )
        val outFile = File(agentDir, "models.json")
        atomicWrite(outFile, content)
        return outFile to target
    }

    /**
     * Writes `<projectRoot>/AGENTS.md` from `JarvisPreferences.toAgentsMarkdown(...)`.
     */
    fun writeAgentsMd(
        projectRoot: File,
        preferences: JarvisPreferences,
        deviceSummary: String
    ): File {
        projectRoot.mkdirs()
        val outFile = File(projectRoot, "AGENTS.md")
        atomicWrite(outFile, preferences.toAgentsMarkdown(deviceSummary))
        return outFile
    }

    private fun atomicWrite(dest: File, content: String) {
        val tmp = File(dest.parentFile, ".${dest.name}.tmp")
        tmp.writeText(content, StandardCharsets.UTF_8)
        if (!tmp.renameTo(dest)) {
            dest.writeText(content, StandardCharsets.UTF_8)
            tmp.delete()
        }
    }
}
