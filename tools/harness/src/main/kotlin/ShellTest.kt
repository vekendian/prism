import org.vekendian.prism.root.RootManager
import org.vekendian.prism.root.RootScripts
import org.vekendian.prism.root.SuShell
import org.vekendian.prism.root.RootFs
import org.vekendian.prism.root.Shell
import org.vekendian.prism.root.ShellResult
import org.vekendian.prism.game.RootScan
import java.io.File

private fun verifyShell(name: String, condition: Boolean, detail: () -> String = { "" }) {
    if (!condition) {
        println("FAIL  $name  ${detail()}")
        System.exit(1)
    }
    println("PASS  $name")
}

/** A shell that dies the way a real one does: one bad command and it is gone. */
private class DyingShell(private val real: Shell) : Shell {
    var runs = 0
    override fun run(command: String, timeoutMs: Long): ShellResult {
        runs++
        return real.run(command, timeoutMs)
    }
}

fun main() {
    // A real persistent shell, exactly like the one on the device.
    val shell = SuShell.wrap(ProcessBuilder("/bin/sh").start())
    verifyShell("persistent shell opens", shell.isUsable)

    val inspect = shell.run(RootScripts.inspect())
    verifyShell("inspect runs", inspect.success) { inspect.stderr }
    verifyShell("shell alive after inspect", shell.isUsable)

    // The bug that broke the device: a scan that ends with `exit` kills the
    // shell, and every later command reports "root shell is closed".
    val first = shell.run(RootScripts.gameScan("com.fingersoft.hcr2"))
    verifyShell("first scan succeeds", first.success) { first.stderr }
    verifyShell("shell alive after a scan", shell.isUsable) { "the scan killed the shell" }

    val second = shell.run(RootScripts.gameScan("com.fingersoft.hcr2"))
    verifyShell("second scan succeeds", second.success) { second.stderr }
    verifyShell("shell still alive", shell.isUsable)

    val status = RootManager.inspect(shell)
    verifyShell("inspect still works", status.available) { status.error ?: "" }

    // RootFs reopens a shell that died mid-install.
    val dying = DyingShell(shell)
    var reopened = 0
    val fs = RootFs(
        initialShell = dying,
        stagingDir = "/tmp/enginetest/stage",
        ownerId = null,
        managedRoots = emptyList(),
        reopenShell = { reopened++; shell }
    )
    val dir = "/tmp/enginetest/reopen-probe"
    File(dir).mkdirs()
    verifyShell("read through the shell", fs.isDirectory(dir))

    // Simulate the manager reaping the shell: the next call must recover.
    val dead = SuShell.wrap(ProcessBuilder("/bin/sh").start())
    dead.close()
    verifyShell("closed shell is not usable", !dead.isUsable)
    val recovering = RootFs(
        initialShell = dead,
        stagingDir = "/tmp/enginetest/stage",
        ownerId = null,
        managedRoots = emptyList(),
        reopenShell = { reopened++; shell }
    )
    verifyShell("RootFs reopens a dead shell", recovering.isDirectory(dir)) { "no reopen" }
    verifyShell("reopen was used", reopened > 0)

    shell.close()
    verifyShell("closed shell reports closed", !shell.isUsable)
    val afterClose = shell.run("id -u")
    verifyShell("closed shell refuses work", !afterClose.success && afterClose.stderr.contains("closed")) {
        afterClose.stderr
    }

    println("\nSHELL CHECKS PASSED")
}
