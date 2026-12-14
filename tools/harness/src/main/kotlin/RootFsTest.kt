import org.vekendian.prism.core.LocalFs
import org.vekendian.prism.root.RootFs
import org.vekendian.prism.root.Shell
import org.vekendian.prism.root.ShellResult
import java.io.File

/** Runs each command in a throwaway `sh`, standing in for `su`. */
class LocalShell : Shell {
    override fun run(command: String, timeoutMs: Long): ShellResult {
        val process = ProcessBuilder("/bin/sh", "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        val code = process.waitFor()
        return ShellResult(code, output)
    }
}

fun main() {
    val base = File("/tmp/enginetest/rootsim").apply { deleteRecursively(); mkdirs() }
    val game = File(base, "game").apply { mkdirs() }
    val cache = File(base, "cache").apply { mkdirs() }
    val local = File(base, "local").apply { mkdirs() }

    val fs = RootFs(
        initialShell = LocalShell(),
        stagingDir = cache.absolutePath,
        ownerId = null, // no chown/restorecon in the simulation
        managedRoots = listOf(game.absolutePath + "/")
    )

    // mkdirs + exists + isDirectory
    check("mkdirs nested", fs.mkdirs(game.absolutePath + "/packages/sub"))
    check("exists after mkdirs", fs.exists(game.absolutePath + "/packages/sub"))
    check("isDirectory", fs.isDirectory(game.absolutePath + "/packages/sub"))

    // write/read text round trip (binary-safe staging)
    val textPath = game.absolutePath + "/packages/sub/a.json"
    check("writeText", fs.writeText(textPath, """{"hello":"world"}"""))
    check("readText", fs.readText(textPath) == """{"hello":"world"}""", fs.readText(textPath) ?: "null")

    // append
    fs.appendText(game.absolutePath + "/packages/log.txt", "line1\n")
    fs.appendText(game.absolutePath + "/packages/log.txt", "line2\n")
    check("appendText", fs.readText(game.absolutePath + "/packages/log.txt") == "line1\nline2\n")

    // bytes round trip
    val bytes = ByteArray(300) { (it % 251).toByte() }
    val binPath = game.absolutePath + "/packages/sub/blob.bin"
    check("writeBytes", fs.writeBytes(binPath, bytes))
    check("readBytes identical", fs.readBytes(binPath)?.contentEquals(bytes) == true)

    // copy from local
    File(local, "source.png").writeText("IMAGE")
    val destPath = game.absolutePath + "/packages/sub/deep/dir/source.png"
    check("copyFromLocal creates parents", fs.copyFromLocal(File(local, "source.png").absolutePath, destPath))
    check("copied content", fs.readText(destPath) == "IMAGE")

    // list
    val listed = fs.list(game.absolutePath + "/packages/sub")
    check("list children", listed.size == 3, listed.toString())

    // copy within fs + rename
    val copyPath = game.absolutePath + "/packages/sub/source_copy.png"
    check("copy within fs", fs.copy(destPath, copyPath))
    check("copy content", fs.readText(copyPath) == "IMAGE")
    val renamed = game.absolutePath + "/packages/sub/renamed.png"
    check("rename", fs.rename(copyPath, renamed) && fs.exists(renamed) && !fs.exists(copyPath))

    // directory copy (recursive) like ensurePrefixed does
    val srcDir = game.absolutePath + "/packages/pkg.zip"
    fs.mkdirs(srcDir + "/textures")
    fs.writeText(srcDir + "/textures/x.png", "X")
    val destDir = game.absolutePath + "/packages/prism_pkg.zip"
    check("copyRecursive", fs.copyRecursive(srcDir, destDir))
    check("recursive copy content", fs.readText(destDir + "/textures/x.png") == "X")
    check("deleteRecursive original", fs.deleteRecursive(srcDir) && !fs.exists(srcDir))

    // md5 + batch md5
    val md5Single = fs.md5(destDir + "/textures/x.png")
    check("md5 single", md5Single != null && md5Single.length == 32, md5Single ?: "null")
    val md5Batch = fs.md5Many(listOf(destDir + "/textures/x.png", destPath))
    check("md5Many count", md5Batch.size == 2, md5Batch.toString())
    check("md5Many matches single", md5Batch[destDir + "/textures/x.png"] == md5Single)

    // size
    check("size", fs.size(destDir + "/textures/x.png") == 1L, fs.size(destDir + "/textures/x.png").toString())

    // paths with spaces and quotes
    val weird = game.absolutePath + "/packages/it's a dir/file with space.txt"
    check("mkdirs weird path", fs.mkdirs(weird.substringBeforeLast('/')))
    check("write weird path", fs.writeText(weird, "ok"))
    check("read weird path", fs.readText(weird) == "ok")
    check("delete weird dir", fs.deleteRecursive(game.absolutePath + "/packages/it's a dir"))

    // commit with an owner is skipped when ownerId is null
    fs.commit()
    check("commit no-op without owner", fs.exists(destDir))

    println(if (failures == 0) "\nROOTFS CHECKS PASSED" else "\n$failures ROOTFS CHECK(S) FAILED")
    if (failures != 0) System.exit(1)
}
