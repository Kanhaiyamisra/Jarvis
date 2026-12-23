package io.github.kanhaiyamisra.jarvis.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream

class ProjectManagerTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun `starter project seeds files, lists sorted tree, and counts lines`() {
        val pm = ProjectManager(tempDir.newFolder("projects"))
        val starter = pm.ensureStarterProject()
        assertEquals("weather-app", starter.name)
        assertEquals(4, starter.fileCount)

        val tree = pm.listFileTree(starter.id)
        // Directory `src` must sort ahead of root files.
        assertTrue(tree.first().isDirectory)
        assertEquals("src", tree.first().name)
        assertEquals(2, tree.first().children.size)

        val appJs = tree.first().children.first { it.name == "app.js" }
        assertTrue(appJs.lineCount >= 20)
        assertEquals("js", appJs.extension)
    }

    @Test
    fun `create, read, write, diff, and delete project files safely`() {
        val pm = ProjectManager(tempDir.newFolder("projects"))
        val proj = pm.createProject("My Todo App!")
        assertEquals("my-todo-app", proj.id)

        pm.createFile(proj.id, "src/index.js", "let cache = {};\nexport default cache;\n")
        val content = pm.readFile(proj.id, "src/index.js")
        assertTrue(content.contains("let cache = {};"))

        val diff = pm.writeFile(proj.id, "src/index.js", "const cache = new Map();\nexport default cache;\n")
        assertTrue(diff.hasChanges)
        assertEquals(1, diff.addedCount)
        assertEquals(1, diff.removedCount)
        val plain = diff.toPlainText()
        assertTrue(plain.contains("-let cache = {};"))
        assertTrue(plain.contains("+const cache = new Map();"))

        assertTrue(pm.deleteEntry(proj.id, "src/index.js"))
        assertFalse(pm.deleteEntry(proj.id, "src/index.js"))
        assertTrue(pm.deleteProject(proj.id))
    }

    @Test
    fun `path traversal guard rejects escaping and absolute paths`() {
        val pm = ProjectManager(tempDir.newFolder("projects"))
        val proj = pm.ensureStarterProject()

        val badPaths = listOf(
            "../outside.txt",
            "src/../../escape.txt",
            "/etc/passwd",
            "C:\\Windows\\System32\\cmd.exe",
            "bad\u0000name.txt",
            ""
        )
        for (bad in badPaths) {
            var threw = false
            try {
                pm.resolveSafeFile(proj.id, bad)
            } catch (_: SecurityException) {
                threw = true
            }
            assertTrue("Expected SecurityException for path: $bad", threw)
        }
    }

    @Test
    fun `unified diff handles identical content and multi-line additions`() {
        val same = ProjectManager.computeUnifiedDiff("a\nb\n", "a\nb\n", "test.txt")
        assertFalse(same.hasChanges)
        assertEquals(0, same.lines.size)

        val added = ProjectManager.computeUnifiedDiff("line1\nline2", "line1\nline2\nline3\nline4", "notes.md")
        assertEquals(2, added.addedCount)
        assertEquals(0, added.removedCount)
        assertTrue(added.toPlainText().contains("+line3"))
    }

    @Test
    fun `pure Java tar_gz extractor unpacks nested files and rejects zip-slip entries`() {
        val validTarGz = buildSyntheticTarGz(
            listOf(
                "node_modules/pkg/index.js" to "export const ok = true;\n",
                "node_modules/pkg/sub/data.json" to "{}\n"
            )
        )
        val outDir = tempDir.newFolder("extracted-ok")
        PiBundleExtractor.extractTarGz(ByteArrayInputStream(validTarGz), outDir)
        assertEquals(
            "export const ok = true;\n",
            outDir.resolve("node_modules/pkg/index.js").readText(StandardCharsets.UTF_8)
        )
        assertTrue(outDir.resolve("node_modules/pkg/sub/data.json").exists())

        val evilTarGz = buildSyntheticTarGz(listOf("../evil.txt" to "boom"))
        var blocked = false
        try {
            PiBundleExtractor.extractTarGz(ByteArrayInputStream(evilTarGz), tempDir.newFolder("extracted-evil"))
        } catch (_: SecurityException) {
            blocked = true
        }
        assertTrue("Expected zip-slip tar entry to throw SecurityException", blocked)
    }

    private fun buildSyntheticTarGz(entries: List<Pair<String, String>>): ByteArray {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gz ->
            for ((name, body) in entries) {
                val data = body.toByteArray(StandardCharsets.UTF_8)
                val header = ByteArray(512)
                val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
                System.arraycopy(nameBytes, 0, header, 0, nameBytes.size)
                // mode 0644
                writeAscii(header, 100, "0000644\u0000")
                writeAscii(header, 108, "0000000\u0000")
                writeAscii(header, 116, "0000000\u0000")
                writeAscii(header, 124, "%011o\u0000".format(data.size))
                writeAscii(header, 136, "00000000000\u0000")
                // checksum spaces
                for (i in 148 until 156) header[i] = ' '.code.toByte()
                header[156] = '0'.code.toByte()
                writeAscii(header, 257, "ustar\u0000")
                writeAscii(header, 263, "00")
                var sum = 0
                for (b in header) sum += (b.toInt() and 0xFF)
                writeAscii(header, 148, "%06o\u0000 ".format(sum))
                gz.write(header)
                gz.write(data)
                val pad = (512 - (data.size % 512)) % 512
                if (pad > 0) gz.write(ByteArray(pad))
            }
            // Two zero blocks end tar archive
            gz.write(ByteArray(1024))
        }
        return baos.toByteArray()
    }

    private fun writeAscii(buf: ByteArray, offset: Int, value: String) {
        val bytes = value.toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(bytes, 0, buf, offset, bytes.size)
    }
}
