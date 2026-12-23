package io.github.kanhaiyamisra.jarvis.workspace

import io.github.kanhaiyamisra.jarvis.common.model.CloudProviderType
import io.github.kanhaiyamisra.jarvis.common.model.JarvisPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class PiRpcProtocolTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun `strict LF-only splitter preserves U+2028 and U+2029 inside JSON strings`() {
        val lineSep = "\u2028"
        val paraSep = "\u2029"
        val record1 = """{"type":"message_update","assistantMessageEvent":{"type":"text_delta","contentIndex":0,"delta":"hi${lineSep}there${paraSep}friend"}}"""
        val record2 = """{"type":"agent_settled","aborted":false}"""
        val combined = "$record1\r\n$record2\n".toByteArray(StandardCharsets.UTF_8)

        // Feed in small odd-sized byte chunks to force mid-UTF-8-sequence splits.
        val splitter = LfOnlyJsonlSplitter()
        val out = mutableListOf<String>()
        var idx = 0
        while (idx < combined.size) {
            val len = minOf(5, combined.size - idx)
            out.addAll(splitter.feed(combined, idx, len))
            idx += len
        }
        splitter.flush()?.let { out.add(it) }

        assertEquals(2, out.size)
        assertEquals(record1, out[0])
        assertEquals(record2, out[1])

        val parsed1 = PiRpcParser.parse(out[0]) as PiRpcRecord.MessageUpdate
        assertEquals("text_delta", parsed1.eventType)
        assertTrue(parsed1.delta.contains(lineSep))
        assertTrue(parsed1.delta.contains(paraSep))
    }

    @Test
    fun `readStream consumes full LF-delimited stream without splitting on Unicode separators`() {
        val payload = "{\"type\":\"response\",\"id\":\"req-9\",\"command\":\"get_state\",\"success\":true,\"data\":{\"note\":\"a\u2028b\"}}\n"
        val lines = mutableListOf<String>()
        LfOnlyJsonlSplitter.readStream(ByteArrayInputStream(payload.toByteArray(StandardCharsets.UTF_8)), bufferSize = 7) {
            lines.add(it)
        }
        assertEquals(1, lines.size)
        val parsed = PiRpcParser.parse(lines[0]) as PiRpcRecord.Response
        assertEquals("req-9", parsed.id)
        assertTrue(parsed.success)
    }

    @Test
    fun `parser handles message_update, tool execution lifecycle, agent_settled, and extension_ui_request`() {
        val thinkEv = PiRpcParser.parse(
            """{"type":"message_update","assistantMessageEvent":{"type":"thinking_delta","contentIndex":0,"delta":"plan..."}}"""
        ) as PiRpcRecord.MessageUpdate
        assertEquals("thinking_delta", thinkEv.eventType)
        assertEquals("plan...", thinkEv.delta)

        val toolStart = PiRpcParser.parse(
            """{"type":"tool_execution_start","toolCallId":"call_1","toolName":"edit","args":{"path":"src/app.js","oldText":"let cache = {};","newText":"const cache = new Map();"}}"""
        ) as PiRpcRecord.ToolExecutionStart
        assertEquals("call_1", toolStart.toolCallId)
        assertEquals("edit", toolStart.toolName)

        val title = PiRpcClient.formatStepTitle(toolStart.toolName, toolStart.args, isError = false)
        assertTrue(title.contains("Edited 1 lines"))

        val toolEnd = PiRpcParser.parse(
            """{"type":"tool_execution_end","toolCallId":"call_1","toolName":"edit","result":{"content":[{"type":"text","text":"Updated"}],"details":{"diff":"- old\n+ new"}},"isError":false,"durationMs":42}"""
        ) as PiRpcRecord.ToolExecutionEnd
        assertEquals(42L, toolEnd.durationMs)
        assertEquals("- old\n+ new", toolEnd.diffText)
        assertFalse(toolEnd.isError)

        val settled = PiRpcParser.parse("""{"type":"agent_settled","aborted":true}""") as PiRpcRecord.AgentSettled
        assertTrue(settled.aborted)

        val uiReq = PiRpcParser.parse(
            """{"type":"extension_ui_request","id":"ui-1","method":"confirm","title":"Run rm?","message":"Delete temp file?"}"""
        ) as PiRpcRecord.ExtensionUiRequest
        assertEquals("ui-1", uiReq.id)
        assertEquals("confirm", uiReq.method)
        assertEquals("Run rm?", uiReq.title)
    }

    @Test
    fun `models config writer produces valid Pi v1_11_0 JSON for local and cloud providers`() {
        val localPrefs = JarvisPreferences(
            activeCloudProvider = CloudProviderType.LOCAL,
            visionEnabled = true,
            deepThinkEnabled = true
        )
        val localTarget = PiModelsConfigWriter.resolveTarget(
            preferences = localPrefs,
            localServerPort = 18080,
            localModelId = "spark-x2.6-1.7b",
            localContextTokens = 8192,
            localSupportsVision = true
        )
        val localJson = Json.parseToJsonElement(
            PiModelsConfigWriter.buildModelsConfigJson(localTarget, 18080, "spark-x2.6-1.7b", 8192, true, true)
        ).jsonObject
        val localProvider = localJson["providers"]!!.jsonObject["jarvis-local"]!!.jsonObject
        assertEquals("http://127.0.0.1:18080/v1", localProvider["baseUrl"]!!.jsonPrimitive.content)
        assertEquals("openai-completions", localProvider["api"]!!.jsonPrimitive.content)
        val localModel = localProvider["models"]!!.jsonArray[0].jsonObject
        assertEquals(
            listOf("text", "image"),
            localModel["input"]!!.jsonArray.map { it.jsonPrimitive.content }
        )
        assertEquals(8192, localModel["contextWindow"]!!.jsonPrimitive.content.toInt())

        // Vision OFF omits "image"
        val noVisionJson = Json.parseToJsonElement(
            PiModelsConfigWriter.buildModelsConfigJson(
                localTarget.copy(supportsVision = false),
                18080,
                "spark-x2.6-1.7b",
                4096,
                localSupportsVision = false
            )
        ).jsonObject
        val noVisionInput = noVisionJson["providers"]!!.jsonObject["jarvis-local"]!!
            .jsonObject["models"]!!.jsonArray[0].jsonObject["input"]!!.jsonArray
            .map { it.jsonPrimitive.content }
        assertEquals(listOf("text"), noVisionInput)

        // Cloud provider uses env var reference (never plaintext key in models.json)
        val cloudPrefs = JarvisPreferences(
            activeCloudProvider = CloudProviderType.GEMINI,
            cloudModelId = "gemini-2.5-flash",
            visionEnabled = true
        )
        val (writtenFile, cloudTarget) = PiModelsConfigWriter.writeModelsConfig(
            agentDir = tempDir.newFolder("pi-agent"),
            preferences = cloudPrefs,
            localServerPort = 18080
        )
        assertTrue(writtenFile.exists())
        val cloudJson = Json.parseToJsonElement(writtenFile.readText()).jsonObject
        val googleProvider = cloudJson["providers"]!!.jsonObject["google"]!!.jsonObject
        assertEquals("google-generative-ai", googleProvider["api"]!!.jsonPrimitive.content)
        assertEquals("\$GEMINI_API_KEY", googleProvider["apiKey"]!!.jsonPrimitive.content)
        assertEquals("google", cloudTarget.providerId)
        assertNotNull(cloudTarget.apiKeyEnvVar)
        assertNull(localTarget.apiKeyEnvVar)

        val agentsFile = PiModelsConfigWriter.writeAgentsMd(
            projectRoot = tempDir.newFolder("proj"),
            preferences = localPrefs.copy(userName = "Kanhaiya"),
            deviceSummary = "Snapdragon 4 Gen 2 AE / 8 GB RAM"
        )
        val agentsText = agentsFile.readText()
        assertTrue(agentsText.contains("Kanhaiya"))
        assertTrue(agentsText.contains("get_device_status"))
    }
}
