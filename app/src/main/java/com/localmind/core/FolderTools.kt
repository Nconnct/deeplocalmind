package com.localmind.core

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.IOException

/**
 * File tools the model can call inside the folder the user picked.
 * Deleted and overwritten files are first copied into ".localmind_trash" in that folder.
 */
class FolderTools(context: Context, treeUri: Uri) {

    data class Outcome(val output: String, val summary: String)

    private val resolver = context.applicationContext.contentResolver
    private val root: DocumentFile? = DocumentFile.fromTreeUri(context.applicationContext, treeUri)
    val rootName: String = root?.name ?: "folder"

    fun isUsable(): Boolean = root != null && root.canRead() && root.canWrite()

    fun execute(call: ToolCall): Outcome {
        val a = call.args
        return try {
            when (call.name) {
                "list_files" -> listFiles(a["path"] ?: ".", a["recursive"]?.trim()?.lowercase() == "true")
                "read_file" -> readFile(need(a, "path"), a["start_line"]?.trim()?.toIntOrNull(), a["end_line"]?.trim()?.toIntOrNull())
                "write_file" -> writeFile(need(a, "path"), a["content"] ?: "")
                "edit_file" -> editFile(need(a, "path"), need(a, "old_text"), a["new_text"] ?: "")
                "delete_file" -> deleteFile(need(a, "path"))
                "make_dir" -> makeDir(need(a, "path"))
                "search" -> search(need(a, "text"), a["path"] ?: ".")
                "draw_image" -> drawImage(need(a, "path"), need(a, "drawing"), a["fps"]?.trim()?.toIntOrNull() ?: 8)
                else -> fail(
                    call.name,
                    "Unknown tool '${call.name}'. Available: list_files, read_file, write_file, edit_file, delete_file, make_dir, search, draw_image, save_notes."
                )
            }
        } catch (e: Exception) {
            fail(call.name, e.message ?: e.javaClass.simpleName)
        }
    }

    // ---- tools ------------------------------------------------------------

    private fun listFiles(path: String, recursive: Boolean): Outcome {
        val dir = find(path) ?: throw IOException("Not found: $path")
        if (!dir.isDirectory) throw IOException("$path is a file, not a folder")
        val lines = ArrayList<String>()
        fun walk(d: DocumentFile, prefix: String, depth: Int) {
            val kids = d.listFiles().sortedWith(compareBy({ !it.isDirectory }, { (it.name ?: "").lowercase() }))
            for (k in kids) {
                if (lines.size >= MAX_LIST) return
                val name = k.name ?: continue
                if (name == TRASH) continue
                if (k.isDirectory) {
                    lines.add("$prefix$name/")
                    if (recursive && depth < 4 && name !in SKIP_DIRS) walk(k, "$prefix$name/", depth + 1)
                } else {
                    lines.add("$prefix$name  (${k.length()} bytes)")
                }
            }
        }
        walk(dir, "", 0)
        val shown = if (lines.isEmpty()) "(empty)" else lines.joinToString("\n")
        val more = if (lines.size >= MAX_LIST) "\n[list truncated at $MAX_LIST entries]" else ""
        return Outcome("Contents of $path:\n$shown$more", "✓ list_files · $path")
    }

    private fun readFile(path: String, start: Int?, end: Int?): Outcome {
        val f = find(path) ?: throw IOException("Not found: $path")
        if (f.isDirectory) throw IOException("$path is a folder")
        if (f.length() > MAX_READ_BYTES) throw IOException("File is too large to read (${f.length()} bytes)")
        val text = readText(f)
        if (text.indexOf('\u0000') >= 0) throw IOException("$path looks like a binary file")
        val lines = text.split("\n")
        val s = (start ?: 1).coerceAtLeast(1)
        if (s > lines.size) throw IOException("start_line is past the end of the file (${lines.size} lines)")
        val e = (end ?: (s + 399)).coerceAtMost(lines.size).coerceAtLeast(s)
        var body = lines.subList(s - 1, e).joinToString("\n")
        var note = ""
        if (body.length > MAX_OUT) {
            body = body.take(MAX_OUT)
            note = "\n[output truncated; use start_line and end_line to read more]"
        }
        return Outcome("[$path · lines $s-$e of ${lines.size}]\n$body$note", "✓ read_file · $path")
    }

    private fun writeFile(path: String, content: String): Outcome {
        store(path, content.toByteArray(Charsets.UTF_8))
        val lines = content.count { it == '\n' } + 1
        return Outcome("OK: wrote $path ($lines lines, ${content.length} characters)", "✓ wrote $path ($lines lines)")
    }

    private fun drawImage(path: String, drawing: String, fps: Int): Outcome {
        val lower = path.lowercase()
        if (!lower.endsWith(".png") && !lower.endsWith(".gif")) {
            throw IllegalArgumentException("path must end in .png or .gif")
        }
        val r = ImageRenderer.render(drawing, lower.endsWith(".gif"), fps)
        store(path, r.bytes)
        return Outcome(
            "OK: saved $path (${r.width}x${r.height}, ${r.frames} frame(s), ${r.bytes.size} bytes)",
            "✓ drew $path (${r.frames} frame(s))",
        )
    }

    /** Creates or overwrites a file (parent folders included), keeping a backup of the old one. */
    private fun store(path: String, bytes: ByteArray) {
        val parts = segments(path)
        if (parts.isEmpty()) throw IllegalArgumentException("Empty path")
        val dir = ensureDir(parts.dropLast(1))
        val name = parts.last()
        val existing = dir.findFile(name)
        if (existing != null && existing.isDirectory) throw IOException("$path is a folder")
        val target: DocumentFile = if (existing != null) {
            backup(existing)
            existing
        } else {
            dir.createFile("application/octet-stream", name) ?: throw IOException("Cannot create $path")
        }
        val out = resolver.openOutputStream(target.uri, "wt") ?: throw IOException("Cannot write $path")
        out.use { it.write(bytes) }
    }

    private fun editFile(path: String, old: String, new: String): Outcome {
        val f = find(path) ?: throw IOException("Not found: $path")
        if (f.isDirectory) throw IOException("$path is a folder")
        val text = readText(f)
        val first = text.indexOf(old)
        if (first < 0) throw IOException("old_text was not found in $path. Read the file again and copy the text exactly.")
        if (text.indexOf(old, first + old.length) >= 0) {
            throw IOException("old_text appears more than once in $path. Include more surrounding lines so it is unique.")
        }
        backup(f)
        writeText(f, text.substring(0, first) + new + text.substring(first + old.length))
        return Outcome("OK: edited $path", "✓ edited $path")
    }

    private fun deleteFile(path: String): Outcome {
        if (segments(path).isEmpty()) throw IllegalArgumentException("Cannot delete the project root")
        val f = find(path) ?: throw IOException("Not found: $path")
        val saved = backup(f)
        if (!f.delete()) throw IOException("Could not delete $path")
        val note = if (saved) " (a copy is in $TRASH)" else " (too large to back up, so it was removed without a copy)"
        return Outcome("OK: deleted $path$note", "✓ deleted $path")
    }

    private fun makeDir(path: String): Outcome {
        ensureDir(segments(path))
        return Outcome("OK: folder $path exists", "✓ made folder $path")
    }

    private fun search(text: String, path: String): Outcome {
        val start = find(path) ?: throw IOException("Not found: $path")
        if (!start.isDirectory) throw IOException("$path is a file; give a folder to search")
        val needle = text.lowercase()
        val hits = ArrayList<String>()
        var visited = 0
        fun walk(d: DocumentFile, rel: String) {
            for (k in d.listFiles()) {
                if (hits.size >= MAX_HITS || visited > MAX_VISIT) return
                val name = k.name ?: continue
                val p = if (rel.isEmpty()) name else "$rel/$name"
                if (k.isDirectory) {
                    if (name !in SKIP_DIRS && name != TRASH) walk(k, p)
                } else {
                    visited++
                    if (k.length() in 1..MAX_SEARCH_BYTES && !BINARY_EXT.containsMatchIn(name)) {
                        val content = try {
                            readText(k)
                        } catch (e: Exception) {
                            continue
                        }
                        content.split("\n").forEachIndexed { i, line ->
                            if (hits.size < MAX_HITS && line.lowercase().contains(needle)) {
                                hits.add("$p:${i + 1}: ${line.trim().take(160)}")
                            }
                        }
                    }
                }
            }
        }
        walk(start, segments(path).joinToString("/"))
        val result = if (hits.isEmpty()) "No matches for \"$text\"." else hits.joinToString("\n")
        return Outcome(result, "✓ search · \"${text.take(30)}\"")
    }

    // ---- helpers ----------------------------------------------------------

    private fun need(a: Map<String, String>, key: String): String =
        a[key]?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Missing parameter '$key'")

    private fun fail(tool: String, msg: String) = Outcome("Error: $msg", "✗ $tool: ${msg.take(80)}")

    private fun segments(path: String): List<String> {
        val parts = path.trim().replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) throw IllegalArgumentException("'..' is not allowed in paths")
        return parts
    }

    private fun find(path: String): DocumentFile? {
        var cur: DocumentFile = root ?: return null
        for (seg in segments(path)) cur = cur.findFile(seg) ?: return null
        return cur
    }

    private fun ensureDir(parts: List<String>): DocumentFile {
        var cur: DocumentFile = root ?: throw IOException("The project folder is not available")
        for (seg in parts) {
            val next = cur.findFile(seg)
            cur = when {
                next == null -> cur.createDirectory(seg) ?: throw IOException("Cannot create folder '$seg'")
                next.isDirectory -> next
                else -> throw IOException("'$seg' is a file, not a folder")
            }
        }
        return cur
    }

    private fun readText(f: DocumentFile): String =
        resolver.openInputStream(f.uri)?.bufferedReader()?.use { it.readText() }
            ?: throw IOException("Cannot open ${f.name}")

    private fun writeText(f: DocumentFile, text: String) {
        val out = resolver.openOutputStream(f.uri, "wt") ?: throw IOException("Cannot write ${f.name}")
        out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    /** Copies a file or folder into the trash folder. Returns false if it was too big. */
    private fun backup(f: DocumentFile): Boolean {
        return try {
            val trash = ensureDir(listOf(TRASH))
            val name = "${System.currentTimeMillis()}_${f.name ?: "item"}"
            if (f.isDirectory) {
                val dst = trash.createDirectory(name) ?: return false
                copyTree(f, dst, intArrayOf(0, 0))
            } else {
                if (f.length() > MAX_BACKUP_BYTES) return false
                val dst = trash.createFile("application/octet-stream", name) ?: return false
                copyFile(f, dst)
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun copyTree(src: DocumentFile, dst: DocumentFile, counter: IntArray): Boolean {
        for (k in src.listFiles()) {
            val n = k.name ?: continue
            if (n == TRASH) continue
            if (k.isDirectory) {
                val d = dst.createDirectory(n) ?: return false
                if (!copyTree(k, d, counter)) return false
            } else {
                counter[0]++
                counter[1] += (k.length() / 1024).toInt()
                if (counter[0] > 400 || counter[1] > 51200) return false
                val file = dst.createFile("application/octet-stream", n) ?: return false
                copyFile(k, file)
            }
        }
        return true
    }

    private fun copyFile(src: DocumentFile, dst: DocumentFile) {
        val input = resolver.openInputStream(src.uri) ?: return
        val output = resolver.openOutputStream(dst.uri, "wt") ?: return
        input.use { i -> output.use { o -> i.copyTo(o) } }
    }

    companion object {
        const val TRASH = ".localmind_trash"
        private const val MAX_LIST = 300
        private const val MAX_READ_BYTES = 1_000_000L
        private const val MAX_OUT = 6000
        private const val MAX_HITS = 40
        private const val MAX_VISIT = 1500
        private const val MAX_SEARCH_BYTES = 300_000L
        private const val MAX_BACKUP_BYTES = 5_000_000L
        private val SKIP_DIRS = setOf(".git", "node_modules", "build", ".gradle", ".idea", "dist", "__pycache__")
        private val BINARY_EXT = Regex("\\.(png|jpe?g|gif|webp|ico|pdf|zip|jar|aar|apk|so|class|dex|ttf|otf|mp3|mp4|mov|bin|gguf)$", RegexOption.IGNORE_CASE)

        fun instructions(rootName: String): String = """
You can work inside the user's project folder "$rootName" with tools. To use a tool, write exactly this and then stop and wait for the result:

<tool_call>
<function=TOOL_NAME>
<parameter=PARAMETER_NAME>
VALUE
</parameter>
</function>
</tool_call>

Tools:
- list_files(path, recursive): list a folder. Use "." for the project root. recursive is true or false.
- read_file(path, start_line, end_line): read a text file. The line numbers are optional.
- write_file(path, content): create or overwrite a file. Missing folders are created.
- edit_file(path, old_text, new_text): replace old_text, which must appear exactly once in the file.
- delete_file(path): delete a file or folder. A copy is kept in .localmind_trash.
- make_dir(path): create a folder.
- search(text, path): find text in the files under path.
- draw_image(path, drawing, fps): make a PNG or an animated GIF (path ends in .png or .gif). drawing has one command per line:
  size W H (first line, at most 1024), bg COLOR, rect X Y W H COLOR [RADIUS], oval X Y W H COLOR, circle CX CY R COLOR, line X1 Y1 X2 Y2 COLOR WIDTH, poly COLOR X1 Y1 X2 Y2 X3 Y3 ..., text X Y SIZE COLOR the text, frame (starts the next animation frame; every frame must draw everything). COLOR is #RRGGBB.
- save_notes(text): save your goal, plan and progress (short). Your notes come back if the app is restarted, so update them after each milestone.

Rules: paths are relative to the project root and use forward slashes. Look before you change anything: list_files first, then read_file. For small changes use edit_file instead of rewriting the whole file. Make one tool call at a time. Never claim you changed a file unless the tool result says OK.
Work on your own until the whole task is finished; do not stop to ask for confirmation unless something is truly unclear. Break big jobs into steps and keep your notes up to date. When everything is done, reply with a short summary and no tool call.
You cannot run or compile programs on this phone. For an app or program (APK, EXE, website, and so on), write the complete source project plus a GitHub Actions workflow in .github/workflows that builds the result, and tell the user to push the folder to GitHub to get the build.
""".trim()
    }
}
