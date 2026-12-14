package org.vekendian.prism.root

import android.util.Log
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Result of one shell command. */
class ShellResult(val exitCode: Int, val stdout: String, val stderr: String = "") {
    val success: Boolean get() = exitCode == 0
}

/**
 * Anything that can run a shell command. [SuShell] is the real one; the
 * interface keeps the root filesystem testable off-device.
 */
interface Shell {
    fun run(command: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): ShellResult

    fun runOk(command: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): Boolean =
        run(command, timeoutMs).success

    companion object {
        const val DEFAULT_TIMEOUT_MS = 180_000L

        /** Quotes a value for safe use as a single shell word. */
        fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
    }
}

/**
 * A single long-lived root shell.
 *
 * Every command is terminated with a sentinel echo so the exit status is real
 * rather than inferred from "did the process end". One shell is kept open for
 * the whole session, which means one su prompt instead of one per file, and
 * stderr is folded into stdout at startup so output ordering is preserved.
 *
 * This is what makes Prism work the same on Magisk, KernelSU, APatch and any
 * other `su` provider: it only assumes an interactive root shell on stdin.
 */
class SuShell private constructor(
    private val process: Process,
    /** True when the shell was opened in the global mount namespace. */
    val mountMaster: Boolean = false
) : Shell {

    private val writer = BufferedWriter(OutputStreamWriter(process.outputStream, Charsets.UTF_8))
    private val lines = LinkedBlockingQueue<String>()

    @Volatile
    private var dead = false

    private val readerThread = Thread({
        try {
            BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    lines.put(line)
                }
            }
        } catch (e: Exception) {
            // Process died; the sentinel below unblocks any waiter.
        } finally {
            lines.put(EOF)
        }
    }, "prism-su-reader").apply {
        isDaemon = true
        start()
    }

    /** False once the shell has exited or timed out; callers reopen a new one. */
    val isUsable: Boolean get() = !dead

    @Synchronized
    override fun run(command: String, timeoutMs: Long): ShellResult {
        if (dead) return ShellResult(-1, "", "root shell is closed")

        try {
            writer.write(command)
            writer.write("\n")
            writer.write("echo $MARK\$?\n")
            writer.flush()
        } catch (e: Exception) {
            dead = true
            return ShellResult(-1, "", "root shell write failed: ${e.message}")
        }

        val output = StringBuilder()
        val deadline = System.currentTimeMillis() + timeoutMs

        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) {
                dead = true
                return ShellResult(-1, output.toString(), "timed out after ${timeoutMs}ms")
            }
            val line = lines.poll(remaining, TimeUnit.MILLISECONDS)
                ?: continue
            if (line == EOF) {
                dead = true
                return ShellResult(-1, output.toString(), "root shell exited")
            }
            if (line.startsWith(MARK)) {
                val code = line.substring(MARK.length).trim().toIntOrNull() ?: -1
                return ShellResult(code, output.toString())
            }
            output.append(line).append('\n')
        }
    }

    fun close() {
        try {
            writer.write("exit\n")
            writer.flush()
        } catch (e: Exception) {
            // already gone
        }
        dead = true
        try {
            process.destroy()
        } catch (e: Exception) {
            // ignore
        }
    }

    companion object {
        private const val TAG = "PrismSu"
        private const val MARK = "__PRISM_EXIT__"
        private const val EOF = "__PRISM_EOF__"

        /** Where `su` lives on the root implementations we support. */
        private val SU_CANDIDATES = listOf(
            "su",
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su"
        )

        /**
         * Opens a root shell, trying every known su location.
         * [grantTimeoutMs] covers the manager's approval dialog.
         */
        /** Wraps an already-running root process. Used by the tests. */
        internal fun wrap(process: Process): SuShell = SuShell(process)

        fun open(grantTimeoutMs: Long = 90_000L): SuShell? {
            // Global mount namespace first: an app's own namespace can hide
            // paths a root shell would otherwise see, and this is what root
            // file managers do. Plain su is the fallback.
            for (mountMaster in listOf(true, false)) {
                for (candidate in SU_CANDIDATES) {
                    var process: Process? = null
                    try {
                        val command = if (mountMaster) {
                            listOf(candidate, "--mount-master")
                        } else {
                            listOf(candidate)
                        }
                        process = ProcessBuilder(command).start()
                        val shell = SuShell(process, mountMaster)
                        shell.run("exec 2>&1")
                        shell.run(
                            "export PATH=/data/adb/magisk:/data/adb/ksu/bin:/data/adb/ap/bin:" +
                                "/sbin:/system/sbin:/system/bin:/system/xbin:\$PATH"
                        )
                        shell.run("export PAGER=cat")
                        val check = shell.run("id -u", grantTimeoutMs)
                        if (check.success && check.stdout.trim() == "0") {
                            Log.i(TAG, "root shell opened via $candidate (mountMaster=$mountMaster)")
                            return shell
                        }
                        shell.close()
                    } catch (e: Exception) {
                        Log.d(TAG, "su candidate $candidate unavailable: ${e.message}")
                        try {
                            process?.destroy()
                        } catch (ignored: Exception) {
                            // ignore
                        }
                    }
                }
            }
            return null
        }
    }
}
