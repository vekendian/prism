package org.vekendian.prism.root

import org.vekendian.prism.core.LocalFs
import org.vekendian.prism.core.PrismFs
import java.io.File

/**
 * [PrismFs] backed by an `su` shell.
 *
 * The old approach chmod'ed and re-labelled the game's data directory so the
 * app could touch it directly. That fights SELinux, leaves the game with the
 * wrong MLS categories while Prism runs, and breaks on Android 11+ where the
 * data dir is not traversable at all. Instead every read and write goes
 * through root, so the game's data keeps its owner, mode and label.
 *
 * Binary payloads are staged through an app-private directory: root writes the
 * file there with `cp` + `chmod 644`, and the app reads it with plain java.io.
 */
class RootFs(
    initialShell: Shell,
    /** App-private staging directory (cache dir). */
    private val stagingDir: String,
    /** uid:gid that should own files Prism writes, when known. */
    private val ownerId: String?,
    /** Trees that get re-owned and re-labelled on [commit]. */
    private val managedRoots: List<String>,
    /**
     * Reopens the root shell if the manager reaps it mid-operation. Without
     * this, a dead shell would fail every later command in the same install.
     */
    private val reopenShell: (() -> Shell?)? = null
) : PrismFs {

    private var shell: Shell = initialShell

    private val local = LocalFs()
    private var stagingCounter = 0

    private fun q(path: String) = Shell.quote(path)

    private fun stagingFile(): String {
        val dir = File(stagingDir)
        if (!dir.isDirectory) dir.mkdirs()
        return File(dir, "stage_${System.nanoTime()}_${stagingCounter++}").absolutePath
    }

    private fun run(command: String, timeoutMs: Long = Shell.DEFAULT_TIMEOUT_MS): ShellResult {
        val result = shell.run(command, timeoutMs)
        if (result.success || reopenShell == null) return result
        if (!result.stderr.contains("closed") && !result.stderr.contains("exited")) return result

        val fresh = reopenShell() ?: return result
        shell = fresh
        return shell.run(command, timeoutMs)
    }

    override fun exists(path: String): Boolean =
        run("[ -e ${q(path)} ] && echo 1 || echo 0").stdout.trim() == "1"

    override fun isDirectory(path: String): Boolean =
        run("[ -d ${q(path)} ] && echo 1 || echo 0").stdout.trim() == "1"

    override fun list(path: String): List<String> {
        val result = run("ls -1 ${q(path)} 2>/dev/null")
        if (!result.success) return emptyList()
        val prefix = if (path.endsWith("/")) path else "$path/"
        return result.stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { prefix + it }
    }

    override fun mkdirs(path: String): Boolean =
        run("mkdir -p ${q(path)}").success && isDirectory(path)

    override fun delete(path: String): Boolean = run("rm -f ${q(path)}").success

    override fun deleteRecursive(path: String): Boolean =
        run("rm -rf ${q(path)}").success && !exists(path)

    override fun rename(from: String, to: String): Boolean =
        run("mkdir -p ${q(parentOf(to))} && mv -f ${q(from)} ${q(to)}").success

    override fun copy(from: String, to: String): Boolean =
        run(copyScript(from, to)).success

    override fun copyRecursive(from: String, to: String): Boolean =
        run(copyScript(from, to, recursive = true)).success

    override fun copyFromLocal(localPath: String, to: String): Boolean =
        run(copyScript(localPath, to)).success

    override fun copyToLocal(path: String, localPath: String): Boolean =
        run("cp -f ${q(path)} ${q(localPath)} && chmod 644 ${q(localPath)}").success

    override fun readText(path: String): String? {
        val staged = stagingFile()
        return try {
            if (!copyToLocal(path, staged)) return null
            local.readText(staged)
        } finally {
            local.delete(staged)
        }
    }

    override fun writeText(path: String, text: String): Boolean =
        writeBytes(path, text.toByteArray(Charsets.UTF_8))

    override fun appendText(path: String, text: String): Boolean {
        val staged = stagingFile()
        return try {
            if (!local.writeText(staged, text)) return false
            run("mkdir -p ${q(parentOf(path))} && cat ${q(staged)} >> ${q(path)}").success
        } finally {
            local.delete(staged)
        }
    }

    override fun readBytes(path: String): ByteArray? {
        val staged = stagingFile()
        return try {
            if (!copyToLocal(path, staged)) return null
            local.readBytes(staged)
        } finally {
            local.delete(staged)
        }
    }

    override fun writeBytes(path: String, bytes: ByteArray): Boolean {
        val staged = stagingFile()
        return try {
            if (!local.writeBytes(staged, bytes)) return false
            run("mkdir -p ${q(parentOf(path))} && cp -f ${q(staged)} ${q(path)}").success
        } finally {
            local.delete(staged)
        }
    }

    override fun size(path: String): Long {
        val result = run("stat -c %s ${q(path)} 2>/dev/null")
        return result.stdout.trim().toLongOrNull() ?: -1L
    }

    override fun md5(path: String): String? {
        val result = run("md5sum ${q(path)} 2>/dev/null")
        if (!result.success) return null
        return result.stdout.trim().substringBefore(' ').takeIf { it.length == 32 }
    }

    /** One round trip for a whole package instead of one per file. */
    override fun md5Many(paths: List<String>): Map<String, String> {
        if (paths.isEmpty()) return emptyMap()
        val listFile = stagingFile()
        return try {
            // Trailing newline matters: `read` drops a final line without one.
            if (!local.writeText(listFile, paths.joinToString("\n") + "\n")) return emptyMap()
            val result = run(
                "while IFS= read -r f; do [ -f \"\$f\" ] && md5sum \"\$f\"; done < ${q(listFile)}",
                timeoutMs = 600_000L
            )
            local.delete(listFile)
            val map = HashMap<String, String>(paths.size)
            for (line in result.stdout.lines()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val space = trimmed.indexOf(' ')
                if (space <= 0) continue
                val hash = trimmed.substring(0, space)
                var file = trimmed.substring(space + 1).trim()
                if (file.startsWith("*")) file = file.substring(1)
                if (hash.length == 32) map[file] = hash
            }
            map
        } catch (e: Exception) {
            local.delete(listFile)
            emptyMap()
        }
    }

    /**
     * Hands everything Prism wrote back to the game: its uid, its modes and its
     * SELinux label. Runs once per operation, not per file.
     */
    override fun commit() {
        val owner = ownerId ?: return
        val script = StringBuilder()
        for (root in managedRoots) {
            script.append("if [ -d ${q(root)} ]; then ")
            script.append("chown -R $owner ${q(root)} 2>/dev/null; ")
            script.append("find ${q(root)} -type d -exec chmod 700 {} + 2>/dev/null; ")
            script.append("find ${q(root)} -type f -exec chmod 600 {} + 2>/dev/null; ")
            script.append("restorecon -R ${q(root)} 2>/dev/null; ")
            script.append("fi; ")
        }
        script.append("echo done")
        val result = run(script.toString(), timeoutMs = 600_000L)
        if (!result.success) {
            // Not fatal: on a permissive or non-standard SELinux setup the
            // chown already made the files usable by the game.
        }
    }

    override fun close() {
        // The shell is owned by the caller, not by this filesystem.
    }

    private fun copyScript(from: String, to: String, recursive: Boolean = false): String {
        val parent = q(parentOf(to))
        return buildString {
            append("mkdir -p ").append(parent).append(" && ")
            if (recursive) {
                append("mkdir -p ").append(q(to)).append(" && ")
                append("cp -R -f ").append(q(from)).append("/. ").append(q(to)).append("/")
            } else {
                append("if [ -d ").append(q(from)).append(" ]; then ")
                append("mkdir -p ").append(q(to)).append(" && ")
                append("cp -R -f ").append(q(from)).append("/. ").append(q(to)).append("/")
                append("; else cp -f ").append(q(from)).append(' ').append(q(to)).append("; fi")
            }
        }
    }

    private fun parentOf(path: String): String {
        val idx = path.lastIndexOf('/')
        return if (idx <= 0) "/" else path.substring(0, idx)
    }

    companion object {
        /** Reads `stat -c %u:%g` for a directory; null when unavailable. */
        fun ownershipOf(shell: Shell, path: String): String? {
            val result = shell.run("stat -c '%u:%g' ${Shell.quote(path)} 2>/dev/null")
            val value = result.stdout.trim()
            return if (result.success && value.matches(Regex("\\d+:\\d+"))) value else null
        }
    }
}
