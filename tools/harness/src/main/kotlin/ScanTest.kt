import org.vekendian.prism.game.RootScan
import org.vekendian.prism.root.RootScripts
import java.io.File

private fun verifyScan(name: String, condition: Boolean, detail: () -> String = { "" }) {
    if (!condition) {
        println("FAIL  $name  ${detail()}")
        System.exit(1)
    }
    println("PASS  $name")
}

fun main() {
    val shell = LocalShell()
    val pkg = "com.fingersoft.hcr2"

    // ---- no game data anywhere: must be a clean, valid report ----
    val empty = shell.run(RootScripts.gameScan(pkg))
    verifyScan("script exits 0 with no game", empty.success) { empty.stderr }
    verifyScan("no shell syntax errors", !empty.stdout.contains("syntax error") && !empty.stdout.contains("not found:")) { empty.stdout }
    val emptyParsed = RootScan.parse(empty.stdout)
    verifyScan("empty parse has no installs", emptyParsed.installs.isEmpty()) { emptyParsed.report }

    // ---- fake installs, including a dual-app slot far outside 0..10 ----
    val slot0 = File("/data/user/0/$pkg/files/content_cache/packages")
    val slot999 = File("/data/user/999/$pkg/files/content_cache/packages")
    val noContent = File("/data/user/5/$pkg/files")
    listOf(slot0, slot999, noContent).forEach { it.mkdirs() }
    File(slot0, ".packages").writeText("x")
    File(slot999, ".packages").writeText("x")
    File("/data/user/5/$pkg/files/save.dat").writeText("y")

    try {
        val out = shell.run(RootScripts.gameScan(pkg))
        verifyScan("script exits 0 with data", out.success) { out.stderr }
        println(out.stdout.trim().lines().joinToString("\n"))

        val parsed = RootScan.parse(out.stdout)
        verifyScan("finds 3 installs", parsed.installs.size == 3) { parsed.installs.map { it.userSlot }.toString() }
        verifyScan("slots parsed", parsed.installs.map { it.userSlot }.toSet() == setOf("0", "5", "999")) {
            parsed.installs.map { it.userSlot }.toString()
        }
        val s999 = parsed.installs.first { it.userSlot == "999" }
        verifyScan("dual-app slot 999 has content path", s999.contentPath == "/data/user/999/$pkg/files/content_cache/") { s999.contentPath }
        verifyScan("dual-app slot 999 sees the index", s999.indexPresent) { s999.contentPath }
        val s5 = parsed.installs.first { it.userSlot == "5" }
        verifyScan("missing content_cache is reported", s5.contentPath.isEmpty()) { s5.contentPath }
        verifyScan("missing content_cache explains the layout", (s5.note ?: "").contains("save.dat")) { s5.note ?: "null" }
        verifyScan("sorted by slot", parsed.installs.map { it.userSlot } == listOf("0", "5", "999")) {
            parsed.installs.map { it.userSlot }.toString()
        }
        verifyScan("report lists user 999", parsed.report.contains("/data/user/999/$pkg")) { parsed.report }
    } finally {
        File("/data/user").deleteRecursively()
    }

    // ---- installed but no data dir: the message must be actionable ----
    val fake = """
        USERS:Users{0:Owner}
        PKG:package:$pkg
        DATADIR:
        NODIR:1
    """.trimIndent()
    val noDir = RootScan.parse(fake)
    verifyScan("installed flag parsed", noDir.gameInstalled)
    verifyScan("no installs when no dir", noDir.installs.isEmpty())
    verifyScan("no-dir message says to open the game", noDir.report.contains("Open the game once")) { noDir.report }

    // ---- installed, dumpsys points somewhere we cannot see ----
    val unreachable = """
        USERS:Users{0:Owner}
        PKG:package:$pkg
        DATADIR:/data/user/999/$pkg
        NODIR:1
    """.trimIndent()
    val unreachableParsed = RootScan.parse(unreachable)
    verifyScan("unreachable dir is quoted back", unreachableParsed.report.contains("/data/user/999/$pkg")) {
        unreachableParsed.report
    }

    // ---- the same directory reached by two paths is one install ----
    val duplicated = """
        PKG:package:com.fingersoft.hcr2
        DATADIR:/data/user/0/com.fingersoft.hcr2
        INSTALL:0:10123:1:/data/user/0/com.fingersoft.hcr2/files/content_cache
        INSTALL:0:10123:1:/data/data/com.fingersoft.hcr2/files/content_cache
    """.trimIndent()
    val deduped = RootScan.parse(duplicated)
    verifyScan("same dir via two paths is one install", deduped.installs.size == 1) {
        deduped.installs.map { it.contentPath }.toString()
    }
    verifyScan("data dir is not the content dir", deduped.installs.first().dataDir == "/data/user/0/com.fingersoft.hcr2") {
        deduped.installs.first().dataDir
    }

    // ---- diagnostics travel with the report ----
    val withDiag = """
        PKG:package:com.fingersoft.hcr2
        DATADIR:/data/user/0/com.fingersoft.hcr2
        ID:uid=0(root) gid=0(root)
        CTX:u:r:su:s0
        LSDATA:android,com.fingersoft.hcr2,com.android.settings,
        PROBE0:no
        PROBE1:ls: cannot access '/data/data/com.fingersoft.hcr2': No such file or directory
        PROBE2:fail
        NODIR:1
    """.trimIndent()
    val diag = RootScan.parse(withDiag)
    verifyScan("report carries the shell context", diag.report.contains("u:r:su:s0")) { diag.report }
    verifyScan("report carries the probe output", diag.report.contains("PROBE1")) { diag.report }
    verifyScan("report carries the /data/data listing", diag.report.contains("com.android.settings")) { diag.report }

    println("\nSCAN CHECKS PASSED")
}
