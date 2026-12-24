package io.github.kanhaiyamisra.jarvis.workspace

import io.github.kanhaiyamisra.jarvis.common.model.JarvisPreferences
import java.io.File
import java.nio.charset.StandardCharsets

data class PiSkillItem(
    val id: String,
    val name: String,
    val scope: String, // "Global" or "Project"
    val skillDir: File,
    val skillMdFile: File,
    val enabled: Boolean,
    val preview: String
)

data class PiExtensionItem(
    val id: String,
    val name: String,
    val file: File,
    val isBundled: Boolean,
    val enabled: Boolean
)

data class PiPromptTemplateItem(
    val name: String,
    val file: File,
    val content: String
)

data class PiSessionSummary(
    val path: String,
    val fileName: String,
    val name: String,
    val modifiedMs: Long,
    val sizeBytes: Long,
    val entryCount: Int
)

/**
 * Manages the full authentic Official Pi Coding Agent ecosystem on disk:
 * - Global `~/.pi/agent/AGENTS.md` & `SYSTEM.md` + project-local `AGENTS.md`
 * - Skills (`~/.pi/agent/skills/<name>/SKILL.md` and `<project>/.pi/skills/`)
 * - Extensions (bundled `jarvis-web` + `jarvis-device-tools` + user custom `.mjs`/`.ts`)
 * - Prompt Templates (`~/.pi/agent/prompts/<name>.md`)
 * - Persistent sessions (`<project>/.pi/sessions/<id>.jsonl`)
 */
class PiEcosystemManager(
    val agentDir: File,
    val extensionsDir: File
) {
    val globalAgentsFile: File get() = File(agentDir, "AGENTS.md")
    val globalSystemFile: File get() = File(agentDir, "SYSTEM.md")
    val globalSkillsDir: File get() = File(agentDir, "skills")
    val globalPromptsDir: File get() = File(agentDir, "prompts")
    val customExtensionsDir: File get() = File(agentDir, "extensions")
    val modelsJsonFile: File get() = File(agentDir, "models.json")

    fun ensureDirs() {
        agentDir.mkdirs()
        globalSkillsDir.mkdirs()
        globalPromptsDir.mkdirs()
        customExtensionsDir.mkdirs()
    }

    fun readFileText(file: File): String =
        if (file.exists()) runCatching { file.readText(StandardCharsets.UTF_8) }.getOrDefault("") else ""

    fun writeFileText(file: File, content: String): Result<Unit> = runCatching {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        tmp.writeText(content, StandardCharsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(content, StandardCharsets.UTF_8)
            tmp.delete()
        }
    }

    fun projectAgentsFile(projectRoot: File): File = File(projectRoot, "AGENTS.md")
    fun projectSystemFile(projectRoot: File): File = File(projectRoot, ".pi/SYSTEM.md")
    fun projectSkillsDir(projectRoot: File): File = File(projectRoot, ".pi/skills")
    fun projectSessionsDir(projectRoot: File): File = File(projectRoot, ".pi/sessions").apply { mkdirs() }

    fun listSkills(projectRoot: File?): List<PiSkillItem> {
        ensureDirs()
        val items = mutableListOf<PiSkillItem>()
        collectSkills(globalSkillsDir, "Global", items)
        projectRoot?.let { collectSkills(projectSkillsDir(it), "Project", items) }
        return items.sortedBy { "${it.scope}:${it.name}" }
    }

    private fun collectSkills(root: File, scope: String, out: MutableList<PiSkillItem>) {
        if (!root.exists()) return
        root.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            val enabledMd = File(dir, "SKILL.md")
            val disabledMd = File(dir, "SKILL.md.disabled")
            val file = when {
                enabledMd.exists() -> enabledMd
                disabledMd.exists() -> disabledMd
                else -> return@forEach
            }
            val text = readFileText(file)
            val preview = text.lineSequence().firstOrNull { it.isNotBlank() && !it.startsWith("---") }?.take(80).orEmpty()
            out += PiSkillItem(
                id = "$scope:${dir.name}",
                name = dir.name,
                scope = scope,
                skillDir = dir,
                skillMdFile = file,
                enabled = enabledMd.exists(),
                preview = preview
            )
        }
    }

    fun toggleSkill(item: PiSkillItem, enable: Boolean): Result<Unit> = runCatching {
        val target = File(item.skillDir, if (enable) "SKILL.md" else "SKILL.md.disabled")
        if (item.skillMdFile != target && item.skillMdFile.exists()) {
            item.skillMdFile.renameTo(target)
        }
    }

    fun createOrUpdateSkill(name: String, content: String, projectRoot: File? = null): Result<File> = runCatching {
        val safe = name.lowercase().replace(Regex("[^a-z0-9_-]"), "-").trim('-').ifBlank { "custom-skill" }
        val base = if (projectRoot != null) projectSkillsDir(projectRoot) else globalSkillsDir
        val md = File(File(base, safe), "SKILL.md")
        writeFileText(md, content).getOrThrow()
        md
    }

    fun deleteSkill(item: PiSkillItem): Result<Unit> = runCatching {
        item.skillDir.deleteRecursively()
        Unit
    }

    fun listExtensions(): List<PiExtensionItem> {
        ensureDirs()
        val items = mutableListOf<PiExtensionItem>()
        val bundled = listOf(
            "jarvis-web" to File(extensionsDir, "jarvis-web/index.mjs"),
            "jarvis-device-tools" to File(extensionsDir, "jarvis-device-tools/index.mjs")
        )
        bundled.forEach { (id, f) ->
            if (f.exists()) {
                items += PiExtensionItem(id, id, f, isBundled = true, enabled = true)
            }
        }
        customExtensionsDir.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(".mjs") || f.name.endsWith(".js") || f.name.endsWith(".ts"))) {
                items += PiExtensionItem(f.name, f.nameWithoutExtension, f, isBundled = false, enabled = true)
            } else if (f.isFile && f.name.endsWith(".disabled")) {
                items += PiExtensionItem(f.name, f.name.removeSuffix(".disabled"), f, isBundled = false, enabled = false)
            }
        }
        return items
    }

    fun saveCustomExtension(fileName: String, content: String): Result<File> = runCatching {
        ensureDirs()
        val clean = fileName.trim().replace(Regex("[^a-zA-Z0-9._-]"), "-")
        val finalName = if (clean.endsWith(".mjs") || clean.endsWith(".js") || clean.endsWith(".ts")) clean else "$clean.mjs"
        val dest = File(customExtensionsDir, finalName)
        writeFileText(dest, content).getOrThrow()
        dest
    }

    fun toggleCustomExtension(item: PiExtensionItem, enable: Boolean): Result<Unit> = runCatching {
        if (item.isBundled) return@runCatching
        val f = item.file
        val dest = if (enable && f.name.endsWith(".disabled")) {
            File(f.parentFile, f.name.removeSuffix(".disabled"))
        } else if (!enable && !f.name.endsWith(".disabled")) {
            File(f.parentFile, "${f.name}.disabled")
        } else return@runCatching
        f.renameTo(dest)
    }

    fun enabledCustomExtensionPaths(): List<File> =
        listExtensions().filter { !it.isBundled && it.enabled }.map { it.file }

    fun listPromptTemplates(): List<PiPromptTemplateItem> {
        ensureDirs()
        return globalPromptsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".md") }
            ?.sortedBy { it.name }
            ?.map { PiPromptTemplateItem(it.nameWithoutExtension, it, readFileText(it)) }
            .orEmpty()
    }

    fun savePromptTemplate(name: String, content: String): Result<File> = runCatching {
        ensureDirs()
        val safe = name.lowercase().replace(Regex("[^a-z0-9_-]"), "-").trim('-').ifBlank { "template" }
        val file = File(globalPromptsDir, "$safe.md")
        writeFileText(file, content).getOrThrow()
        file
    }

    fun deletePromptTemplate(item: PiPromptTemplateItem): Result<Unit> = runCatching {
        item.file.delete()
        Unit
    }

    fun listSessions(projectRoot: File): List<PiSessionSummary> {
        val dir = projectSessionsDir(projectRoot)
        return dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".jsonl") }
            ?.sortedByDescending { it.lastModified() }
            ?.map { f ->
                var count = 0
                var sessionName = ""
                runCatching {
                    f.useLines(StandardCharsets.UTF_8) { lines ->
                        for (line in lines) {
                            if (line.isBlank()) continue
                            count++
                            if (line.contains("\"session_info\"") && line.contains("\"name\"")) {
                                Regex("\"name\"\\s*:\\s*\"([^\"]+)\"").find(line)?.groupValues?.getOrNull(1)?.let {
                                    sessionName = it
                                }
                            }
                        }
                    }
                }
                PiSessionSummary(
                    path = f.absolutePath,
                    fileName = f.name,
                    name = sessionName.ifBlank { f.nameWithoutExtension.take(28) },
                    modifiedMs = f.lastModified(),
                    sizeBytes = f.length(),
                    entryCount = count
                )
            }.orEmpty()
    }

    /**
     * Fast fuzzy file finder using bundled `rg --files` (falls back to Java walk on host tests).
     */
    fun findProjectFiles(projectRoot: File, query: String, rgBinary: File? = null, limit: Int = 40): List<String> {
        val q = query.trim().lowercase()
        val all = if (rgBinary != null && rgBinary.exists() && rgBinary.canExecute()) {
            runCatching {
                val proc = ProcessBuilder(rgBinary.absolutePath, "--files", "--hidden", "--glob", "!.git", "--glob", "!.pi/sessions")
                    .directory(projectRoot)
                    .redirectErrorStream(true)
                    .start()
                val out = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readLines()
                proc.waitFor()
                out
            }.getOrElse { walkFiles(projectRoot) }
        } else {
            walkFiles(projectRoot)
        }
        return all.filter { rel -> q.isEmpty() || rel.lowercase().contains(q) }.take(limit)
    }

    private fun walkFiles(root: File): List<String> {
        val out = mutableListOf<String>()
        root.walkTopDown()
            .onEnter { d -> d.name != ".git" && d.name != "node_modules" && d.name != "sessions" }
            .filter { it.isFile }
            .forEach { f ->
                out += f.relativeTo(root).path.replace('\\', '/')
                if (out.size >= 400) return out
            }
        return out
    }

    fun syncGlobalAgentsProfile(prefs: JarvisPreferences, deviceSummary: String) {
        ensureDirs()
        if (!globalAgentsFile.exists()) {
            writeFileText(globalAgentsFile, prefs.toAgentsMarkdown(deviceSummary))
        }
    }
}
