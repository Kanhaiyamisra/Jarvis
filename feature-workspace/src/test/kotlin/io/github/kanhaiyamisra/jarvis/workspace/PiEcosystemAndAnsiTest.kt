package io.github.kanhaiyamisra.jarvis.workspace

import androidx.compose.ui.graphics.Color
import io.github.kanhaiyamisra.jarvis.runtime.RuntimeManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PiEcosystemAndAnsiTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun ansiParserStripsSgrAndAppliesColors() {
        val parsed = AnsiTextParser.parse("\u001B[32mjarvis\u001B[0m:\u001B[1;34mapp\u001B[0m$ ls", Color.White)
        assertEquals("jarvis:app$ ls", parsed.text)
        assertTrue(parsed.spanStyles.any { it.item.color == Color(0xFF3FB950) })
        assertTrue(parsed.spanStyles.any { it.item.color == Color(0xFF58A6FF) })
    }

    @Test
    fun piJsonlParserHandlesCompactionEvents() {
        val start = PiRpcParser.parse("""{"type":"auto_compaction_start"}""")
        val end = PiRpcParser.parse("""{"type":"auto_compaction_end","summary":"compacted"}""")
        assertTrue(start is PiRpcRecord.CompactionEvent && start.running)
        assertTrue(end is PiRpcRecord.CompactionEvent && !end.running)
    }

    @Test
    fun ecosystemManagerSupportsSkillsExtensionsPromptsAndFileSearch() {
        val agentDir = temp.newFolder("pi-agent-home")
        val extDir = temp.newFolder("pi-extensions")
        val projDir = temp.newFolder("proj")
        File(projDir, "src").mkdirs()
        File(projDir, "src/index.ts").writeText("console.log('hi')")
        File(projDir, "README.md").writeText("# Demo")

        val eco = PiEcosystemManager(agentDir, extDir)
        eco.createOrUpdateSkill("kotlin-helper", "---\nname: kotlin-helper\ndescription: Helps\n---")
        val skills = eco.listSkills(projDir)
        assertEquals(1, skills.size)
        assertTrue(skills[0].enabled)
        eco.toggleSkill(skills[0], false)
        assertFalse(eco.listSkills(projDir)[0].enabled)

        val ext = eco.saveCustomExtension("my-tool", "export default function(pi){}").getOrThrow()
        assertTrue(ext.exists())
        assertEquals(1, eco.enabledCustomExtensionPaths().size)
        val item = eco.listExtensions().first { !it.isBundled }
        eco.toggleCustomExtension(item, false)
        assertEquals(0, eco.enabledCustomExtensionPaths().size)

        eco.savePromptTemplate("audit", "Check security")
        assertEquals(1, eco.listPromptTemplates().size)

        val found = eco.findProjectFiles(projDir, "index", rgBinary = null)
        assertEquals(listOf("src/index.ts"), found)
    }

    @Test
    fun terminalShellCommandPassesExplicitAshArgvAndNeverBareLibBusyBox() {
        val libDir = temp.newFolder("libs")
        val rtRoot = temp.newFolder("rt")
        val rt = RuntimeManager(libDir, rtRoot)
        val mgr = TerminalSessionManager(rt)
        val bb = File(libDir, "libbusybox.so").apply {
            writeText("#!/bin/sh")
            setExecutable(true)
        }
        val (execFile, args) = mgr.buildShellCommand(libDir, rt.binDir)
        if (execFile == bb) {
            assertEquals("ash", args.firstOrNull())
        }
        assertTrue(args.contains("-l") || execFile.name == "sh")
    }
}
