import org.vekendian.prism.root.RootManager
import org.vekendian.prism.root.RootScripts

fun main() {
    val shell = LocalShell()

    // inspect() runs against this sandbox: uid 0, no root manager present.
    val status = RootManager.inspect(shell)
    println("available=${status.available} provider=${status.provider} selinux=${status.selinux} android=${status.androidRelease}")
    verifyScript("inspect finds uid 0", status.available) { status.error ?: "not available" }
    verifyScript("inspect reports a provider", status.provider.name.isNotEmpty())

    // gameScan() must be syntactically valid and well-formed even with no game.
    val scan = shell.run(RootScripts.gameScan("com.fingersoft.hcr2"))
    verifyScript("gameScan exits 0", scan.success) { scan.stderr }
    verifyScript("gameScan emits PKG line", scan.stdout.contains("PKG:")) { scan.stdout }
    verifyScript("gameScan emits USERS line", scan.stdout.contains("USERS:")) { scan.stdout }
    verifyScript("gameScan has no shell errors", !scan.stdout.contains("syntax error")) { scan.stdout }
    println(scan.stdout.trim().lines().take(4).joinToString("\n"))

    // The INSTALL line format the parser expects, verified with a fake tree.
    val fake = java.io.File("/tmp/enginetest/fakeroot").apply { deleteRecursively(); mkdirs() }
    val script = """
        d=${fake.absolutePath}
        uid=${'$'}(stat -c %u "${'$'}d" 2>/dev/null)
        cc=""
        [ -d "${'$'}d/files/content_cache" ] && cc="${'$'}d/files/content_cache"
        idx=0
        [ -n "${'$'}cc" ] && [ -f "${'$'}cc/packages/.packages" ] && idx=1
        echo "INSTALL:${'$'}n:${'$'}uid:${'$'}idx:${'$'}cc"
    """.trimIndent()
    java.io.File(fake, "files/content_cache/packages").mkdirs()
    java.io.File(fake, "files/content_cache/packages/.packages").writeText("x")
    val line = shell.run("n=0\n$script").stdout.trim()
    val parts = line.removePrefix("INSTALL:").split(":", limit = 4)
    verifyScript("install line has 4 fields", parts.size == 4) { line }
    verifyScript("install line slot", parts[0] == "0") { line }
    verifyScript("install line index flag", parts[2] == "1") { line }
    verifyScript("install line content path", parts[3].endsWith("files/content_cache")) { line }

    println("\nSCRIPT CHECKS PASSED")
}

private fun verifyScript(name: String, condition: Boolean, detail: () -> String = { "" }) {
    if (!condition) {
        println("FAIL  $name  ${detail()}")
        System.exit(1)
    }
    println("PASS  $name")
}
