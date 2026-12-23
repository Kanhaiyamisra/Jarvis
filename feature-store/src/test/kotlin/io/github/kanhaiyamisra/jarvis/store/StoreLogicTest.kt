package io.github.kanhaiyamisra.jarvis.store

import io.github.kanhaiyamisra.jarvis.common.model.CuratedCatalog
import io.github.kanhaiyamisra.jarvis.common.model.Qwen4bVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreLogicTest {

    @Test
    fun `MMProjRegex matches companion projectors and ignores weight gguf files`() {
        val regex = HuggingFaceApiClient.MMProjRegex

        assertTrue(regex.containsMatchIn("mmproj-Q8_0.gguf"))
        assertTrue(regex.containsMatchIn("mmproj-LFM3-VL-2B-BF16.gguf"))
        assertTrue(regex.containsMatchIn("Qwen3.5-4B-mmproj-f16.gguf"))
        assertTrue(regex.containsMatchIn("model_mmproj_Q8_0.gguf"))
        assertTrue(regex.containsMatchIn("model.mmproj.bf16.GGUF"))

        assertFalse(regex.containsMatchIn("Qwen3.5-4B-Q4_K_M.gguf"))
        assertFalse(regex.containsMatchIn("Spark-X2.6-1.7B-Q4_K_M.gguf"))
        assertFalse(regex.containsMatchIn("LFM3-VL-2B-Q4_K_M.gguf"))
        assertFalse(regex.containsMatchIn("mmproj.txt"))
    }

    @Test
    fun `selectBestMmproj prefers Q8_0 then falls back to BF16 then F16 then first match`() {
        val all = listOf(
            HfRepoFile("model-Q4_K_M.gguf", sizeBytes = 100L, lfsSizeBytes = 2_000_000_000L),
            HfRepoFile("mmproj-F16.gguf", sizeBytes = 100L, lfsSizeBytes = 600_000_000L),
            HfRepoFile("mmproj-BF16.gguf", sizeBytes = 100L, lfsSizeBytes = 580_000_000L),
            HfRepoFile("mmproj-Q8_0.gguf", sizeBytes = 100L, lfsSizeBytes = 512_000_000L)
        )
        assertEquals("mmproj-Q8_0.gguf", HuggingFaceApiClient.selectBestMmproj(all)?.fileName)

        val noQ8 = all.filterNot { it.fileName.contains("Q8_0") }
        assertEquals("mmproj-BF16.gguf", HuggingFaceApiClient.selectBestMmproj(noQ8)?.fileName)

        val onlyF16 = all.filterNot { it.fileName.contains("Q8_0") || it.fileName.contains("BF16") }
        assertEquals("mmproj-F16.gguf", HuggingFaceApiClient.selectBestMmproj(onlyF16)?.fileName)

        val onlyWeirdQuant = listOf(
            HfRepoFile("model-Q4_K_M.gguf", sizeBytes = 1_000_000L),
            HfRepoFile("mmproj-custom-F32.gguf", sizeBytes = 900_000L)
        )
        assertEquals("mmproj-custom-F32.gguf", HuggingFaceApiClient.selectBestMmproj(onlyWeirdQuant)?.fileName)

        val noMmproj = listOf(HfRepoFile("Spark-X2.6-1.7B-Q4_K_M.gguf", sizeBytes = 1_090_000_000L))
        assertNull(HuggingFaceApiClient.selectBestMmproj(noMmproj))
    }

    @Test
    fun `parseSearchResponse parses Hugging Face GGUF search JSON cleanly`() {
        val raw = """
            [
              {
                "id": "unsloth/Qwen3.5-4B-GGUF",
                "downloads": 152340,
                "likes": 412,
                "lastModified": "2026-09-01T10:15:00.000Z",
                "tags": ["gguf", "qwen3_5", "vision"],
                "gated": false,
                "library_name": "llama.cpp"
              },
              {
                "modelId": "bartowski/Spark-X2.6-1.7B-GGUF",
                "downloads": 89000,
                "likes": 190,
                "gated": "manual"
              }
            ]
        """.trimIndent()

        val parsed = HuggingFaceApiClient.parseSearchResponse(raw)
        assertEquals(2, parsed.size)
        assertEquals("unsloth/Qwen3.5-4B-GGUF", parsed[0].repoId)
        assertEquals("unsloth", parsed[0].author)
        assertEquals("Qwen3.5-4B-GGUF", parsed[0].modelName)
        assertEquals(152340L, parsed[0].downloads)
        assertEquals(412, parsed[0].likes)
        assertFalse(parsed[0].gated)
        assertEquals("llama.cpp", parsed[0].libraryName)

        assertEquals("bartowski/Spark-X2.6-1.7B-GGUF", parsed[1].repoId)
        assertTrue(parsed[1].gated)
    }

    @Test
    fun `parseRepoTreeResponse prefers LFS size over pointer size`() {
        val raw = """
            [
              {
                "type": "file",
                "path": "LFM3-VL-2B-Q4_K_M.gguf",
                "size": 134,
                "lfs": { "oid": "abc", "size": 1174405120, "pointerSize": 134 }
              },
              {
                "type": "file",
                "path": "mmproj-LFM3-VL-2B-BF16.gguf",
                "size": 132,
                "lfs": { "oid": "def", "size": 397410304, "pointerSize": 132 }
              },
              {
                "type": "directory",
                "path": "extras",
                "size": 0
              }
            ]
        """.trimIndent()

        val files = HuggingFaceApiClient.parseRepoTreeResponse(raw)
        assertEquals(3, files.size)
        assertEquals(1_174_405_120L, files[0].exactSizeBytes)
        assertTrue(files[0].isGguf)
        assertFalse(files[0].isMmproj)

        assertEquals(397_410_304L, files[1].exactSizeBytes)
        assertTrue(files[1].isMmproj)

        assertFalse(files[2].isGguf)
        assertEquals("mmproj-LFM3-VL-2B-BF16.gguf", HuggingFaceApiClient.selectBestMmproj(files)?.fileName)
    }

    @Test
    fun `Qwen3_5_4B variant builder strictly enforces MTP vs Vision mutual exclusion`() {
        val qwen4b = CuratedCatalog.MODELS.first { it.id == "qwen3.5-4b" }

        val mtpTarget = HuggingFaceApiClient.buildCuratedDownloadTarget(
            spec = qwen4b,
            qwen4bVariant = Qwen4bVariant.MTP_SPEED
        )
        assertEquals("unsloth/Qwen3.5-4B-MTP-GGUF", mtpTarget.hfRepoId)
        assertEquals("Qwen3.5-4B-MTP-Q4_K_M.gguf", mtpTarget.fileName)
        assertTrue(mtpTarget.downloadUrl.contains("unsloth/Qwen3.5-4B-MTP-GGUF/resolve/main/Qwen3.5-4B-MTP-Q4_K_M.gguf"))
        assertNull(mtpTarget.mmprojFileName)
        assertNull(mtpTarget.mmprojDownloadUrl)
        assertTrue(mtpTarget.supportsMtp)
        assertFalse(mtpTarget.supportsVision)

        val visionTarget = HuggingFaceApiClient.buildCuratedDownloadTarget(
            spec = qwen4b,
            qwen4bVariant = Qwen4bVariant.VISION
        )
        assertEquals("unsloth/Qwen3.5-4B-GGUF", visionTarget.hfRepoId)
        assertEquals("Qwen3.5-4B-Q4_K_M.gguf", visionTarget.fileName)
        assertTrue(visionTarget.downloadUrl.contains("unsloth/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_K_M.gguf"))
        assertNotNull(visionTarget.mmprojFileName)
        assertEquals("mmproj-Q8_0.gguf", visionTarget.mmprojFileName)
        assertTrue(visionTarget.mmprojDownloadUrl!!.contains("unsloth/Qwen3.5-4B-GGUF/resolve/main/mmproj-Q8_0.gguf"))
        assertTrue(visionTarget.supportsVision)
        assertFalse(visionTarget.supportsMtp)
    }

    @Test
    fun `search URL matches expected Hugging Face API query parameters`() {
        val url = HuggingFaceApiClient.buildSearchUrl("unsloth qwen", limit = 20)
        assertTrue(url.startsWith("https://huggingface.co/api/models?filter=gguf&sort=downloads&direction=-1&limit=20&search="))
        assertTrue(url.contains("unsloth+qwen"))
    }
}
