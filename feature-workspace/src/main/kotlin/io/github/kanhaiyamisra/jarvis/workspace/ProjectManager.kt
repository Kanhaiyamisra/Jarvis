package io.github.kanhaiyamisra.jarvis.workspace

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Path

/**
 * Manages workspace projects under `filesDir/projects/<id>/` with safe path-traversal guards,
 * starter project seeding, compact unified line diffs, and optional Android SAF tree import/export.
 */
class ProjectManager(
    val projectsRootDir: File
) {
    init {
        projectsRootDir.mkdirs()
    }

    fun sanitizeProjectId(raw: String): String {
        val cleaned = raw.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .trim('-', '.', '_')
        return cleaned.ifBlank { DEFAULT_PROJECT_ID }.take(64)
    }

    fun projectDir(projectId: String): File {
        val safeId = sanitizeProjectId(projectId)
        val rootCanonical = projectsRootDir.canonicalFile.toPath().normalize()
        val candidate = File(projectsRootDir, safeId).canonicalFile
        if (!candidate.toPath().normalize().startsWith(rootCanonical)) {
            throw SecurityException("Invalid project id: $projectId")
        }
        return candidate
    }

    /**
     * Ensures at least one clean starter project exists so Workspace opens immediately ready.
     */
    fun ensureStarterProject(): ProjectSummary {
        val existing = listProjects()
        if (existing.isNotEmpty()) return existing.first()
        val dir = projectDir(DEFAULT_PROJECT_ID)
        dir.mkdirs()
        writeStarterFiles(dir)
        return buildSummary(DEFAULT_PROJECT_ID, dir)
    }

    fun listProjects(): List<ProjectSummary> {
        val dirs = projectsRootDir.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
            .orEmpty()
            .sortedByDescending { it.lastModified() }
        return dirs.map { buildSummary(it.name, it) }
    }

    fun createProject(name: String, seedStarter: Boolean = false): ProjectSummary {
        val safeId = sanitizeProjectId(name)
        val dir = projectDir(safeId)
        if (!dir.exists()) {
            dir.mkdirs()
            if (seedStarter) {
                writeStarterFiles(dir)
            } else {
                File(dir, "README.md").writeText(
                    "# ${name.trim().ifBlank { safeId }}\n\nCreated with Jarvis Android.\n",
                    StandardCharsets.UTF_8
                )
            }
        }
        return buildSummary(safeId, dir)
    }

    fun deleteProject(projectId: String): Boolean {
        val dir = projectDir(projectId)
        return dir.exists() && dir.deleteRecursively()
    }

    /**
     * Strictly resolves [relativePath] inside [projectId], blocking traversal (`../`),
     * absolute paths outside root, null bytes, and symlink escapes.
     */
    fun resolveSafeFile(projectId: String, relativePath: String): File {
        if (relativePath.indexOf('\u0000') >= 0) {
            throw SecurityException("Path contains null byte")
        }
        val trimmed = relativePath.trim().replace('\\', '/')
        if (trimmed.isEmpty()) {
            throw SecurityException("Path must not be empty")
        }
        if (trimmed.startsWith("/") || Regex("^[a-zA-Z]:").containsMatchIn(trimmed)) {
            throw SecurityException("Absolute paths are not allowed: $relativePath")
        }

        val rootCanonical: Path = projectDir(projectId).canonicalFile.toPath().normalize()
        val candidate = File(projectDir(projectId), trimmed)
        val resolvedCanonical: Path = candidate.canonicalFile.toPath().normalize()
        if (!resolvedCanonical.startsWith(rootCanonical) || resolvedCanonical == rootCanonical) {
            throw SecurityException("Path traversal blocked: $relativePath")
        }
        return candidate
    }

    fun listFileTree(projectId: String): List<ProjectFileNode> {
        val root = projectDir(projectId)
        if (!root.exists()) return emptyList()
        return buildChildren(root, root)
    }

    fun readFile(projectId: String, relativePath: String): String {
        val file = resolveSafeFile(projectId, relativePath)
        if (!file.exists() || !file.isFile) {
            throw IllegalArgumentException("File not found: $relativePath")
        }
        return file.readText(StandardCharsets.UTF_8)
    }

    /**
     * Writes text content to [relativePath] and returns a compact [UnifiedDiff] against previous content.
     */
    fun writeFile(projectId: String, relativePath: String, content: String): UnifiedDiff {
        val file = resolveSafeFile(projectId, relativePath)
        val previous = if (file.exists() && file.isFile) {
            runCatching { file.readText(StandardCharsets.UTF_8) }.getOrDefault("")
        } else {
            ""
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        tmp.writeText(content, StandardCharsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(content, StandardCharsets.UTF_8)
            tmp.delete()
        }
        return computeUnifiedDiff(previous, content, relativePath)
    }

    fun createFile(projectId: String, relativePath: String, initialContent: String = ""): File {
        val file = resolveSafeFile(projectId, relativePath)
        if (file.exists()) {
            throw IllegalArgumentException("File already exists: $relativePath")
        }
        file.parentFile?.mkdirs()
        file.writeText(initialContent, StandardCharsets.UTF_8)
        return file
    }

    fun createDirectory(projectId: String, relativePath: String): File {
        val dir = resolveSafeFile(projectId, relativePath)
        dir.mkdirs()
        return dir
    }

    fun deleteEntry(projectId: String, relativePath: String): Boolean {
        val target = resolveSafeFile(projectId, relativePath)
        if (!target.exists()) return false
        return if (target.isDirectory) target.deleteRecursively() else target.delete()
    }

    /**
     * Imports a user-selected Android Storage Access Framework folder tree into [projectId].
     */
    fun importFromSafTree(context: Context, treeUri: Uri, projectId: String): Result<Int> =
        runCatching {
            val resolver = context.contentResolver
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val destRoot = projectDir(projectId)
            destRoot.mkdirs()
            importDocumentRecursive(resolver, treeUri, rootDocId, destRoot, 0)
        }

    /**
     * Exports files from [projectId] into a user-selected Android SAF folder tree.
     */
    fun exportToSafTree(context: Context, projectId: String, treeUri: Uri): Result<Int> =
        runCatching {
            val resolver = context.contentResolver
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
            val srcRoot = projectDir(projectId)
            if (!srcRoot.exists()) return@runCatching 0
            exportDirectoryRecursive(resolver, treeUri, rootDocUri, srcRoot)
        }

    private fun importDocumentRecursive(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocId: String,
        destDir: File,
        depth: Int
    ): Int {
        if (depth > MAX_SAF_DEPTH) return 0
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        var importedCount = 0
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val docId = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                val mime = cursor.getString(2).orEmpty()
                if (name in IGNORED_DIRS || name.contains('/') || name.contains('\\') || name == "..") {
                    continue
                }
                val target = File(destDir, name)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    target.mkdirs()
                    importedCount += importDocumentRecursive(resolver, treeUri, docId, target, depth + 1)
                } else {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    resolver.openInputStream(docUri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                        importedCount++
                    }
                }
            }
        }
        return importedCount
    }

    private fun exportDirectoryRecursive(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocUri: Uri,
        srcDir: File
    ): Int {
        var exportedCount = 0
        val existingChildren = listSafChildren(resolver, treeUri, parentDocUri)
        val entries = srcDir.listFiles().orEmpty().filterNot { it.name in IGNORED_DIRS }
        for (entry in entries) {
            if (entry.isDirectory) {
                val dirUri = existingChildren[entry.name]
                    ?: DocumentsContract.createDocument(
                        resolver,
                        parentDocUri,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        entry.name
                    )
                    ?: continue
                exportedCount += exportDirectoryRecursive(resolver, treeUri, dirUri, entry)
            } else {
                val mime = guessMimeType(entry.extension)
                val fileUri = existingChildren[entry.name]
                    ?: DocumentsContract.createDocument(resolver, parentDocUri, mime, entry.name)
                    ?: continue
                resolver.openOutputStream(fileUri, "wt")?.use { output ->
                    entry.inputStream().use { input -> input.copyTo(output) }
                    exportedCount++
                }
            }
        }
        return exportedCount
    }

    private fun listSafChildren(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocUri: Uri
    ): Map<String, Uri> {
        val map = mutableMapOf<String, Uri>()
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME
        )
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                map[name] = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
            }
        }
        return map
    }

    private fun buildChildren(root: File, currentDir: File): List<ProjectFileNode> {
        val entries = currentDir.listFiles().orEmpty()
            .filterNot { it.name in IGNORED_DIRS }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))

        return entries.map { file ->
            val rel = file.relativeTo(root).invariantSeparatorsPath
            if (file.isDirectory) {
                val children = buildChildren(root, file)
                ProjectFileNode(
                    name = file.name,
                    relativePath = rel,
                    isDirectory = true,
                    children = children
                )
            } else {
                ProjectFileNode(
                    name = file.name,
                    relativePath = rel,
                    isDirectory = false,
                    lineCount = countLinesSafe(file),
                    sizeBytes = file.length(),
                    extension = file.extension.lowercase()
                )
            }
        }
    }

    private fun countLinesSafe(file: File): Int {
        if (file.length() == 0L || file.length() > MAX_LINE_COUNT_BYTES) return 0
        return runCatching {
            file.useLines(StandardCharsets.UTF_8) { seq -> seq.count() }
        }.getOrDefault(0)
    }

    private fun buildSummary(id: String, dir: File): ProjectSummary {
        val files = dir.walkTopDown()
            .onEnter { it.name !in IGNORED_DIRS }
            .filter { it.isFile }
            .toList()
        val displayName = if (id == DEFAULT_PROJECT_ID) "weather-app" else id
        return ProjectSummary(
            id = id,
            name = displayName,
            rootDirPath = dir.absolutePath,
            fileCount = files.size,
            lastModifiedMs = files.maxOfOrNull { it.lastModified() } ?: dir.lastModified()
        )
    }

    private fun writeStarterFiles(dir: File) {
        val srcDir = File(dir, "src").apply { mkdirs() }
        File(srcDir, "app.js").writeText(STARTER_APP_JS, StandardCharsets.UTF_8)
        File(srcDir, "styles.css").writeText(STARTER_STYLES_CSS, StandardCharsets.UTF_8)
        File(dir, "index.html").writeText(STARTER_INDEX_HTML, StandardCharsets.UTF_8)
        File(dir, "package.json").writeText(STARTER_PACKAGE_JSON, StandardCharsets.UTF_8)
    }

    companion object {
        const val DEFAULT_PROJECT_ID = "default-workspace"
        private const val MAX_SAF_DEPTH = 12
        private const val MAX_LINE_COUNT_BYTES = 2L * 1024L * 1024L
        private const val MAX_DIFF_LCS_CELLS = 250_000
        private val IGNORED_DIRS = setOf(".git", "node_modules", ".gradle", "build")

        /**
         * Computes a compact unified line diff preview between [before] and [after].
         * Uses LCS dynamic programming for normal files, falling back to trimmed prefix/suffix diff for very large inputs.
         */
        fun computeUnifiedDiff(
            before: String,
            after: String,
            filePath: String,
            contextLines: Int = 2
        ): UnifiedDiff {
            val oldLines = if (before.isEmpty()) emptyList() else before.replace("\r\n", "\n").split('\n')
            val newLines = if (after.isEmpty()) emptyList() else after.replace("\r\n", "\n").split('\n')

            if (oldLines == newLines) {
                return UnifiedDiff(filePath, 0, 0, emptyList())
            }

            val fullOps = if (oldLines.size.toLong() * newLines.size.toLong() <= MAX_DIFF_LCS_CELLS) {
                lcsDiffOps(oldLines, newLines)
            } else {
                prefixSuffixDiffOps(oldLines, newLines)
            }

            val added = fullOps.count { it.type == DiffLineType.ADDED }
            val removed = fullOps.count { it.type == DiffLineType.REMOVED }

            // Trim unchanged lines outside context window around changes.
            val keep = BooleanArray(fullOps.size)
            for (i in fullOps.indices) {
                if (fullOps[i].type != DiffLineType.CONTEXT) {
                    val from = (i - contextLines).coerceAtLeast(0)
                    val to = (i + contextLines).coerceAtMost(fullOps.lastIndex)
                    for (j in from..to) keep[j] = true
                }
            }

            val compacted = fullOps.filterIndexed { index, _ -> keep[index] }
            return UnifiedDiff(filePath, added, removed, compacted)
        }

        private fun lcsDiffOps(oldLines: List<String>, newLines: List<String>): List<DiffLine> {
            val m = oldLines.size
            val n = newLines.size
            val dp = Array(m + 1) { IntArray(n + 1) }

            for (i in m - 1 downTo 0) {
                for (j in n - 1 downTo 0) {
                    dp[i][j] = if (oldLines[i] == newLines[j]) {
                        dp[i + 1][j + 1] + 1
                    } else {
                        maxOf(dp[i + 1][j], dp[i][j + 1])
                    }
                }
            }

            val ops = mutableListOf<DiffLine>()
            var i = 0
            var j = 0
            while (i < m && j < n) {
                if (oldLines[i] == newLines[j]) {
                    ops.add(DiffLine(DiffLineType.CONTEXT, oldLines[i]))
                    i++
                    j++
                } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                    ops.add(DiffLine(DiffLineType.REMOVED, oldLines[i]))
                    i++
                } else {
                    ops.add(DiffLine(DiffLineType.ADDED, newLines[j]))
                    j++
                }
            }
            while (i < m) {
                ops.add(DiffLine(DiffLineType.REMOVED, oldLines[i++]))
            }
            while (j < n) {
                ops.add(DiffLine(DiffLineType.ADDED, newLines[j++]))
            }
            return ops
        }

        private fun prefixSuffixDiffOps(oldLines: List<String>, newLines: List<String>): List<DiffLine> {
            var prefix = 0
            while (prefix < oldLines.size && prefix < newLines.size && oldLines[prefix] == newLines[prefix]) {
                prefix++
            }
            var oldEnd = oldLines.size
            var newEnd = newLines.size
            while (oldEnd > prefix && newEnd > prefix && oldLines[oldEnd - 1] == newLines[newEnd - 1]) {
                oldEnd--
                newEnd--
            }
            val ops = mutableListOf<DiffLine>()
            for (k in 0 until prefix) ops.add(DiffLine(DiffLineType.CONTEXT, oldLines[k]))
            for (k in prefix until oldEnd) ops.add(DiffLine(DiffLineType.REMOVED, oldLines[k]))
            for (k in prefix until newEnd) ops.add(DiffLine(DiffLineType.ADDED, newLines[k]))
            for (k in oldEnd until oldLines.size) ops.add(DiffLine(DiffLineType.CONTEXT, oldLines[k]))
            return ops
        }

        private fun guessMimeType(ext: String): String = when (ext.lowercase()) {
            "js", "mjs", "cjs" -> "application/javascript"
            "json" -> "application/json"
            "html", "htm" -> "text/html"
            "css" -> "text/css"
            "md", "txt", "kt", "py", "ts", "tsx", "jsx", "sh" -> "text/plain"
            else -> "application/octet-stream"
        }

        private const val STARTER_APP_JS = """const cache = new Map();

export async function fetchWeather(city) {
  const key = city.trim().toLowerCase();
  if (cache.has(key)) {
    return { ...cache.get(key), cached: true };
  }
  const res = await fetch(`https://wttr.in/${'$'}{encodeURIComponent(city)}?format=j1`);
  if (!res.ok) {
    throw new Error(`Weather lookup failed (${'$'}{res.status})`);
  }
  const data = await res.json();
  const current = data.current_condition?.[0] ?? {};
  const payload = {
    city,
    tempC: current.temp_C ?? "--",
    summary: current.weatherDesc?.[0]?.value ?? "Unknown"
  };
  cache.set(key, payload);
  return { ...payload, cached: false };
}

export function renderStatus(el, text) {
  if (el) el.textContent = text;
}
"""

        private const val STARTER_STYLES_CSS = """:root {
  color-scheme: dark;
  --bg: #121418;
  --surface: #1a1d24;
  --accent: #14b8a6;
  --text: #f3f4f6;
}

body {
  margin: 0;
  font-family: system-ui, -apple-system, sans-serif;
  background: var(--bg);
  color: var(--text);
  display: grid;
  place-items: center;
  min-height: 100vh;
}

.card {
  background: var(--surface);
  border: 1px solid #2a2e38;
  border-radius: 16px;
  padding: 20px;
  width: min(92vw, 380px);
}

button {
  background: var(--accent);
  color: #052e2b;
  border: 0;
  border-radius: 10px;
  padding: 10px 14px;
  font-weight: 600;
}
"""

        private const val STARTER_INDEX_HTML = """<!doctype html>
<html lang="en">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>weather-app</title>
    <link rel="stylesheet" href="src/styles.css" />
  </head>
  <body>
    <main class="card">
      <h1>Weather App</h1>
      <p id="status">Ready to run inside Jarvis Workspace.</p>
      <button id="check">Check Weather</button>
    </main>
    <script type="module" src="src/app.js"></script>
  </body>
</html>
"""

        private const val STARTER_PACKAGE_JSON = """{
  "name": "weather-app",
  "version": "0.1.0",
  "type": "module",
  "scripts": {
    "test": "node --version"
  }
}
"""
    }
}
