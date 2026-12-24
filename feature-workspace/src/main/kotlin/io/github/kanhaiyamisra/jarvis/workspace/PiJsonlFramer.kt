package io.github.kanhaiyamisra.jarvis.workspace

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Strict LF-only (0x0A) byte-stream JSONL framer complying with Pi v1.11.0 RPC spec.
 * Never uses `BufferedReader.readLine()` because Unicode U+2028/U+2029 are legal inside JSON strings.
 */
class LfOnlyJsonlSplitter {
    private val pending = ByteArrayOutputStream(4096)

    /**
     * Feeds a raw byte chunk from stdout and returns every completed UTF-8 record
     * separated strictly by LF (0x0A), stripping an optional preceding CR (0x0D).
     */
    fun feed(chunk: ByteArray, offset: Int = 0, length: Int = chunk.size - offset): List<String> {
        val completed = mutableListOf<String>()
        val end = offset + length
        var start = offset

        for (i in offset until end) {
            if (chunk[i] == LF_BYTE) {
                if (i > start) {
                    pending.write(chunk, start, i - start)
                }
                completed.add(drainLine())
                start = i + 1
            }
        }

        if (start < end) {
            pending.write(chunk, start, end - start)
        }
        return completed
    }

    /**
     * Flushes any trailing unterminated frame when the stream reaches EOF.
     */
    fun flush(): String? {
        if (pending.size() == 0) return null
        return drainLine().takeIf { it.isNotEmpty() }
    }

    private fun drainLine(): String {
        val bytes = pending.toByteArray()
        pending.reset()
        val effectiveLen = if (bytes.isNotEmpty() && bytes[bytes.lastIndex] == CR_BYTE) {
            bytes.size - 1
        } else {
            bytes.size
        }
        return String(bytes, 0, effectiveLen, StandardCharsets.UTF_8)
    }

    companion object {
        private const val LF_BYTE: Byte = 0x0A
        private const val CR_BYTE: Byte = 0x0D

        /**
         * Reads an InputStream continuously as raw bytes, invoking [onRecord] for each LF-delimited UTF-8 JSONL record.
         */
        fun readStream(input: InputStream, bufferSize: Int = 8192, onRecord: (String) -> Unit) {
            val splitter = LfOnlyJsonlSplitter()
            val buf = ByteArray(bufferSize)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                for (line in splitter.feed(buf, 0, n)) {
                    if (line.isNotEmpty()) onRecord(line)
                }
            }
            splitter.flush()?.let { onRecord(it) }
        }
    }
}

sealed class PiRpcRecord {
    data class Response(
        val id: String?,
        val command: String,
        val success: Boolean,
        val data: JsonElement?,
        val error: String?
    ) : PiRpcRecord()

    data object AgentStart : PiRpcRecord()

    data class AgentEnd(val willRetry: Boolean) : PiRpcRecord()

    data class AgentSettled(val aborted: Boolean) : PiRpcRecord()

    data class MessageUpdate(
        val eventType: String,
        val contentIndex: Int,
        val delta: String,
        val content: String
    ) : PiRpcRecord()

    data class ToolExecutionStart(
        val toolCallId: String,
        val toolName: String,
        val args: JsonObject
    ) : PiRpcRecord()

    data class ToolExecutionUpdate(
        val toolCallId: String,
        val toolName: String,
        val args: JsonObject,
        val partialText: String
    ) : PiRpcRecord()

    data class ToolExecutionEnd(
        val toolCallId: String,
        val toolName: String,
        val resultText: String,
        val diffText: String?,
        val isError: Boolean,
        val durationMs: Long?
    ) : PiRpcRecord()

    data class ThinkingLevelChanged(val level: String) : PiRpcRecord()

    data class ExtensionUiRequest(
        val id: String,
        val method: String,
        val title: String?,
        val message: String?,
        val placeholder: String?,
        val prefill: String?,
        val options: List<String>,
        val notifyType: String?,
        val statusKey: String?,
        val statusText: String?,
        val raw: JsonObject
    ) : PiRpcRecord()

    data class ExtensionError(
        val extensionPath: String,
        val eventName: String,
        val error: String
    ) : PiRpcRecord()

    data class CompactionEvent(
        val running: Boolean,
        val summary: String
    ) : PiRpcRecord()

    data class Unknown(val type: String, val raw: JsonObject) : PiRpcRecord()
}

object PiRpcParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(line: String): PiRpcRecord {
        val obj = json.parseToJsonElement(line).jsonObject
        val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return when (type) {
            "response" -> PiRpcRecord.Response(
                id = obj["id"]?.jsonPrimitive?.contentOrNull,
                command = obj["command"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                success = obj["success"]?.jsonPrimitive?.booleanOrNull ?: false,
                data = obj["data"],
                error = obj["error"]?.jsonPrimitive?.contentOrNull
            )
            "agent_start" -> PiRpcRecord.AgentStart
            "agent_end" -> PiRpcRecord.AgentEnd(
                willRetry = obj["willRetry"]?.jsonPrimitive?.booleanOrNull ?: false
            )
            "agent_settled" -> PiRpcRecord.AgentSettled(
                aborted = obj["aborted"]?.jsonPrimitive?.booleanOrNull ?: false
            )
            "message_update" -> {
                val ev = obj["assistantMessageEvent"]?.jsonObject
                PiRpcRecord.MessageUpdate(
                    eventType = ev?.get("type")?.jsonPrimitive?.contentOrNull.orEmpty(),
                    contentIndex = ev?.get("contentIndex")?.jsonPrimitive?.intOrNull ?: 0,
                    delta = ev?.get("delta")?.jsonPrimitive?.contentOrNull.orEmpty(),
                    content = ev?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
                )
            }
            "tool_execution_start" -> PiRpcRecord.ToolExecutionStart(
                toolCallId = obj["toolCallId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                toolName = obj["toolName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                args = obj["args"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: JsonObject(emptyMap())
            )
            "tool_execution_update" -> {
                val partial = obj["partialResult"]?.let { runCatching { it.jsonObject }.getOrNull() }
                PiRpcRecord.ToolExecutionUpdate(
                    toolCallId = obj["toolCallId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    toolName = obj["toolName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    args = obj["args"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: JsonObject(emptyMap()),
                    partialText = extractContentText(partial)
                )
            }
            "tool_execution_end" -> {
                val resultObj = obj["result"]?.let { runCatching { it.jsonObject }.getOrNull() }
                val detailsObj = resultObj?.get("details")?.let { runCatching { it.jsonObject }.getOrNull() }
                PiRpcRecord.ToolExecutionEnd(
                    toolCallId = obj["toolCallId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    toolName = obj["toolName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    resultText = extractContentText(resultObj),
                    diffText = detailsObj?.get("diff")?.jsonPrimitive?.contentOrNull,
                    isError = obj["isError"]?.jsonPrimitive?.booleanOrNull ?: false,
                    durationMs = obj["durationMs"]?.jsonPrimitive?.longOrNull
                )
            }
            "thinking_level_changed" -> PiRpcRecord.ThinkingLevelChanged(
                level = obj["level"]?.jsonPrimitive?.contentOrNull.orEmpty()
            )
            "extension_ui_request" -> PiRpcRecord.ExtensionUiRequest(
                id = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                method = obj["method"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                title = obj["title"]?.jsonPrimitive?.contentOrNull,
                message = obj["message"]?.jsonPrimitive?.contentOrNull,
                placeholder = obj["placeholder"]?.jsonPrimitive?.contentOrNull,
                prefill = obj["prefill"]?.jsonPrimitive?.contentOrNull,
                options = obj["options"]?.let { el ->
                    runCatching { el.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrDefault(emptyList())
                } ?: emptyList(),
                notifyType = obj["notifyType"]?.jsonPrimitive?.contentOrNull,
                statusKey = obj["statusKey"]?.jsonPrimitive?.contentOrNull,
                statusText = obj["statusText"]?.jsonPrimitive?.contentOrNull,
                raw = obj
            )
            "extension_error" -> PiRpcRecord.ExtensionError(
                extensionPath = obj["extensionPath"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                eventName = obj["event"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                error = obj["error"]?.jsonPrimitive?.contentOrNull.orEmpty()
            )
            "auto_compaction_start", "compaction_start" -> PiRpcRecord.CompactionEvent(
                running = true,
                summary = obj["reason"]?.jsonPrimitive?.contentOrNull ?: "Compacting context…"
            )
            "auto_compaction_end", "compaction_end" -> {
                val resObj = obj["result"]?.let { runCatching { it.jsonObject }.getOrNull() }
                val summary = resObj?.get("summary")?.jsonPrimitive?.contentOrNull
                    ?: obj["errorMessage"]?.jsonPrimitive?.contentOrNull
                    ?: "Context compacted"
                PiRpcRecord.CompactionEvent(
                    running = false,
                    summary = summary
                )
            }
            else -> PiRpcRecord.Unknown(type, obj)
        }
    }

    private fun extractContentText(resultObj: JsonObject?): String {
        val contentArr = resultObj?.get("content")?.let {
            runCatching { it.jsonArray }.getOrNull()
        } ?: return ""
        return contentArr.mapNotNull { element ->
            val block = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
            if (block["type"]?.jsonPrimitive?.contentOrNull == "text") {
                block["text"]?.jsonPrimitive?.contentOrNull
            } else {
                null
            }
        }.joinToString("\n")
    }
}
