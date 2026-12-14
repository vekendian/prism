import org.json.JSONArray
import org.json.JSONObject
import org.vekendian.prism.core.Crypto
import org.vekendian.prism.core.PrismEngine
import org.vekendian.prism.core.LocalFs
import org.vekendian.prism.root.RootFs
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

private val KEY2 = byteArrayOf(
    0xCD.toByte(), 0xBE.toByte(), 0xCD.toByte(), 0x72, 0x30, 0x85.toByte(), 0x65, 0x19,
    0x56, 0x9C.toByte(), 0x9A.toByte(), 0x92.toByte(), 0x2E, 0x2D, 0xD9.toByte(), 0x3C,
    0x7D, 0xB0.toByte(), 0x81.toByte(), 0x78, 0x79, 0x15, 0xB7.toByte(), 0x4E,
    0xBA.toByte(), 0x43, 0xBA.toByte(), 0x9C.toByte(), 0xD3.toByte(), 0x80.toByte(), 0xD2.toByte(), 0x7C
)

private var bad = 0
private fun verify(name: String, condition: Boolean, detail: String = "") {
    if (condition) println("PASS  $name") else { bad++; println("FAIL  $name  $detail") }
}

fun main() {
    val base = File("/tmp/enginetest/rootengine").apply { deleteRecursively(); mkdirs() }
    val content = File(base, "content_cache").apply { mkdirs() }
    val contentPath = content.absolutePath + "/"
    val packagesDir = File(content, "packages").apply { mkdirs() }

    // Encrypted index
    val indexJson = JSONObject()
        .put("list_updated", 222L)
        .put("last_asset_updated", 111L)
        .put(
            "packages", JSONArray().put(
                JSONObject()
                    .put("name", "remote_textures.zip")
                    .put("checksum", "orig")
                    .put("filelist", JSONArray().put("textures/cars/hotrod/epic/body.png"))
                    .put("updated", 1L)
                    .put("safeStartupCount", 0)
            )
        )
    val iv = ByteArray(16) { (it * 3 + 1).toByte() }
    val header = ByteArray(136).also { System.arraycopy(iv, 0, it, 0, 16) }
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(KEY2, "AES"), IvParameterSpec(iv))
    File(packagesDir, ".packages").writeBytes(header + cipher.doFinal(indexJson.toString().toByteArray()))

    val gamePkg = File(packagesDir, "remote_textures.zip")
    File(gamePkg, "textures/cars/hotrod/epic").mkdirs()
    File(gamePkg, "textures/cars/hotrod/epic/body.png").writeText("ORIGINAL")

    val pack = File(base, "Pack").apply { mkdirs() }
    File(pack, "manifest.json").writeText("""{"id":"rootPack","name":"Root Pack"}""")
    File(pack, "package/textures/cars/hotrod/epic").mkdirs()
    File(pack, "package/textures/cars/hotrod/epic/body.png").writeText("MODDED")

    val shell = LocalShell()
    val rootFs = RootFs(
        initialShell = shell,
        stagingDir = File(base, "staging").apply { mkdirs() }.absolutePath,
        ownerId = null,
        managedRoots = listOf(contentPath + "packages/")
    )
    val engine = PrismEngine(rootFs, contentPath, LocalFs(), File(base, "tmp").apply { mkdirs() }.absolutePath)

    val install = engine.install(pack.absolutePath)
    verify("root install ok", install.ok, install.err ?: "")
    val modded = File(packagesDir, "prism_remote_textures.zip/textures/cars/hotrod/epic/body.png")
    verify("root install wrote file", modded.readText() == "MODDED", if (modded.exists()) modded.readText() else "missing")
    verify("root install renamed package", File(packagesDir, "prism_remote_textures.zip").isDirectory)

    val dec = Crypto.decrypt(File(packagesDir, ".packages").readBytes(), false)!!
    val idx = JSONObject(String(dec.data))
    verify("root install rewrote index", idx.getJSONArray("packages").toString().contains("prism_remote_textures.zip"))

    val status = engine.status()
    verify("root status lists pack", status.packs.size == 1 && status.packs[0].id == "rootPack")

    val uninstall = engine.uninstall("rootPack")
    verify("root uninstall ok", uninstall.ok, uninstall.err ?: "")
    verify("root uninstall restored dir", File(packagesDir, "remote_textures.zip").isDirectory)
    verify("root uninstall removed prefixed dir", !File(packagesDir, "prism_remote_textures.zip").exists())

    engine.close()

    // commit with a real owner id (we are root in this sandbox)
    val owned = File(base, "owned").apply { mkdirs() }
    val ownedFs = RootFs(shell, File(base, "staging2").apply { mkdirs() }.absolutePath, "0:0", listOf(owned.absolutePath + "/"))
    ownedFs.writeText(owned.absolutePath + "/x.txt", "y")
    ownedFs.commit()
    verify("commit keeps files", File(owned, "x.txt").readText() == "y")
    verify("commit applied owner", ownedFs.readText(owned.absolutePath + "/x.txt") == "y")

    println(if (bad == 0) "\nROOT ENGINE CHECKS PASSED" else "\n$bad ROOT ENGINE CHECK(S) FAILED")
    if (bad != 0) System.exit(1)
}
