package io.github.kanhaiyamisra.jarvis.workspace

import io.github.kanhaiyamisra.jarvis.common.model.CloudProviderType
import kotlinx.serialization.Serializable

enum class WorkspaceTab(val label: String) {
    PI_AGENT("Pi Agent"),
    FILES("Files"),
    TREE_STEPS("Tree"),
    TERMINAL("Live Pi"),
    CONFIG("Config");

    companion object {
        val STEPS: WorkspaceTab get() = TREE_STEPS
    }
}

enum class PiConnectionState {
    STOPPED,
    STARTING,
    READY,
    RUNNING,
    ERROR
}

enum class WorkspaceStepStatus {
    RUNNING,
    SUCCEEDED,
    ERROR
}

enum class DiffLineType {
    CONTEXT,
    ADDED,
    REMOVED
}

data class DiffLine(
    val type: DiffLineType,
    val content: String
)

data class UnifiedDiff(
    val filePath: String,
    val addedCount: Int,
    val removedCount: Int,
    val lines: List<DiffLine>
) {
    val hasChanges: Boolean get() = addedCount > 0 || removedCount > 0

    fun toPlainText(): String = buildString {
        appendLine("--- a/$filePath")
        appendLine("+++ b/$filePath")
        for (line in lines) {
            val prefix = when (line.type) {
                DiffLineType.ADDED -> "+"
                DiffLineType.REMOVED -> "-"
                DiffLineType.CONTEXT -> " "
            }
            append(prefix).appendLine(line.content)
        }
    }.trimEnd()
}

@Serializable
data class WorkspaceStep(
    val id: String,
    val toolName: String,
    val title: String,
    val argsSummary: String,
    val status: WorkspaceStepStatus = WorkspaceStepStatus.RUNNING,
    val durationMs: Long? = null,
    val detailText: String = "",
    val diffText: String? = null,
    val isError: Boolean = false,
    val startedAtMs: Long = 0L
)

data class PiSlashCommandInfo(
    val name: String,
    val description: String,
    val source: String = "builtin"
)

data class PiTreeNodeUi(
    val id: String,
    val parentId: String?,
    val role: String,
    val preview: String,
    val depth: Int,
    val isActive: Boolean = false,
    val timestamp: String = ""
)

data class PiChatTurn(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val thinkingText: String = "",
    val steps: List<WorkspaceStep> = emptyList(),
    val isStreaming: Boolean = false,
    val contextNote: String = ""
)

data class ProjectSummary(
    val id: String,
    val name: String,
    val rootDirPath: String,
    val fileCount: Int,
    val lastModifiedMs: Long
)

data class ProjectFileNode(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val lineCount: Int = 0,
    val sizeBytes: Long = 0L,
    val extension: String = "",
    val children: List<ProjectFileNode> = emptyList()
)

data class PiModelTarget(
    val providerId: String,
    val modelId: String,
    val providerType: CloudProviderType,
    val baseUrl: String,
    val api: String,
    val apiKeyEnvVar: String?,
    val supportsVision: Boolean,
    val contextWindow: Int,
    val maxTokens: Int
)

data class PiPromptImage(
    val base64Data: String,
    val mimeType: String = "image/jpeg"
)

data class TerminalLine(
    val id: Long,
    val text: String,
    val isCommand: Boolean = false,
    val isError: Boolean = false
)

sealed class PiStreamEvent {
    data object AgentStart : PiStreamEvent()
    data class TextDelta(val contentIndex: Int, val delta: String) : PiStreamEvent()
    data class TextEnd(val contentIndex: Int, val content: String) : PiStreamEvent()
    data class ThinkingDelta(val contentIndex: Int, val delta: String) : PiStreamEvent()
    data class ThinkingEnd(val contentIndex: Int, val content: String) : PiStreamEvent()
    data class ToolStarted(val step: WorkspaceStep) : PiStreamEvent()
    data class ToolUpdated(val step: WorkspaceStep) : PiStreamEvent()
    data class ToolFinished(val step: WorkspaceStep) : PiStreamEvent()
    data class ThinkingLevelChanged(val level: String) : PiStreamEvent()
    data class CompactionEvent(val running: Boolean, val summary: String = "") : PiStreamEvent()
    data class Notification(val message: String, val notifyType: String) : PiStreamEvent()
    data class StatusUpdate(val key: String, val text: String?) : PiStreamEvent()
    data class ExtensionError(val extensionPath: String, val eventName: String, val error: String) : PiStreamEvent()
    data class AgentEnd(val willRetry: Boolean) : PiStreamEvent()
    data class AgentSettled(val aborted: Boolean) : PiStreamEvent()
    data class ProcessError(val message: String) : PiStreamEvent()
}
