import org.json.JSONArray
import org.json.JSONObject
import org.vekendian.prism.core.Crypto
import org.vekendian.prism.core.LocalFs
import org.vekendian.prism.core.PrismEngine
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

private val KEY = byteArrayOf(
    0xCD.toByte(), 0xBE.toByte(), 0xCD.toByte(), 0x72, 0x30, 0x85.toByte(), 0x65, 0x19,
    0x56, 0x9C.toByte(), 0x9A.toByte(), 0x92.toByte(), 0x2E, 0x2D, 0xD9.toByte(), 0x3C,
    0x7D, 0xB0.toByte(), 0x81.toByte(), 0x78, 0x79, 0x15, 0xB7.toByte(), 0x4E,
    0xBA.toByte(), 0x43, 0xBA.toByte(), 0x9C.toByte(), 0xD3.toByte(), 0x80.toByte(), 0xD2.toByte(), 0x7C
)

var failures = 0
fun check(name: String, condition: Boolean, detail: String = "") {
    if (condition) println("PASS  $name") else { failures++; println("FAIL  $name  $detail") }
}

/** Writes a .packages container the way the game ships it. */
fun writeIndexFile(path: File, json: String) {
    val iv = ByteArray(16) { (it * 7 + 3).toByte() }
    val header = ByteArray(136)
    System.arraycopy(iv, 0, header, 0, 16)
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(KEY, "AES"), IvParameterSpec(iv))
    val ciphertext = cipher.doFinal(json.toByteArray())
    path.parentFile.mkdirs()
    path.writeBytes(header + ciphertext)
}

fun readIndexJson(path: File): JSONObject {
    val data = path.readBytes()
    val dec = Crypto.decrypt(data, gamestatus = false) ?: error("could not decrypt index")
    val text = String(dec.data)
    return JSONObject(text)
}

fun entryFor(index: JSONObject, name: String): JSONObject? {
    val list = index.getJSONArray("packages")
    for (i in 0 until list.length()) {
        val e = list.getJSONObject(i)
        if (e.optString("name") == name) return e
    }
    return null
}

fun main() {
    val root = File("/tmp/enginetest/work").apply { deleteRecursively(); mkdirs() }
    val content = File(root, "content_cache").apply { mkdirs() }
    val contentPath = content.absolutePath + "/"
    val packagesDir = File(content, "packages").apply { mkdirs() }

    val originalJson = JSONObject()
        .put("last_asset_updated", 111L)
        .put("list_updated", 222L)
        .put(
            "packages", JSONArray().put(
                JSONObject()
                    .put("name", "remote_vehicle_paints_2.zip")
                    .put("checksum", "originalchecksum")
                    .put("filelist", JSONArray().put("textures/cars/jeep/epic/jeep_evil_epic/chassis.png"))
                    .put("updated", 1L)
                    .put("safeStartupCount", 0)
            )
        )
    writeIndexFile(File(packagesDir, ".packages"), originalJson.toString())

    // Original game content on disk.
    val gamePkgDir = File(packagesDir, "remote_vehicle_paints_2.zip")
    File(gamePkgDir, "textures/cars/jeep/epic/jeep_evil_epic").mkdirs()
    File(gamePkgDir, "textures/cars/jeep/epic/jeep_evil_epic/chassis.png").writeText("ORIGINAL")

    // ---- pack A: one texture, flat "package/" layout ----
    val packA = File(root, "PackA").apply { mkdirs() }
    File(packA, "manifest.json").writeText("""{"id":"packA","name":"Pack A","version":"1"}""")
    File(packA, "package/textures/cars/jeep/epic/jeep_evil_epic").mkdirs()
    File(packA, "package/textures/cars/jeep/epic/jeep_evil_epic/chassis.png").writeText("PACK_A")

    // sanity: can we read our own synthetic container back?
    run {
        val raw = File(packagesDir, ".packages").readBytes()
        println("index bytes=${raw.size}")
        val dec = Crypto.decrypt(raw, gamestatus = false)
        println("decrypt result=${dec?.data?.size} prefix=${dec?.data?.let { String(it).take(60) }}")
    }

    val engine = PrismEngine(LocalFs(), contentPath, LocalFs(), root.absolutePath)

    val installA = engine.install(packA.absolutePath)
    check("install packA ok", installA.ok, installA.err ?: "")
    check("install reports 1 package", installA.packageCount == 1, "got ${installA.packageCount}")
    check("install reports 1 file", installA.totalFiles == 1, "got ${installA.totalFiles}")
    check("install wrote index", installA.indexWritten)

    val prefixedDir = File(packagesDir, "prism_remote_vehicle_paints_2.zip")
    check("package renamed with prefix", prefixedDir.isDirectory)
    check("original dir removed", !gamePkgDir.exists())
    check(
        "file copied into package",
        File(prefixedDir, "textures/cars/jeep/epic/jeep_evil_epic/chassis.png").readText() == "PACK_A"
    )
    check(".prism tracker written", File(packagesDir, ".prism").isFile)

    val indexAfterA = readIndexJson(File(packagesDir, ".packages"))
    check("index entry renamed", entryFor(indexAfterA, "prism_remote_vehicle_paints_2.zip") != null)
    check("index has no original entry", entryFor(indexAfterA, "remote_vehicle_paints_2.zip") == null)
    check(
        "checksum rebuilt",
        entryFor(indexAfterA, "prism_remote_vehicle_paints_2.zip")!!.optString("checksum") != "originalchecksum"
    )
    check("last_asset_updated preserved", indexAfterA.optLong("last_asset_updated") == 111L)

    val statusA = engine.status()
    check("status lists one pack", statusA.packs.size == 1, "got ${statusA.packs.size}")
    check("status pack id", statusA.packs.firstOrNull()?.id == "packA")
    check("status priority 0", statusA.packs.firstOrNull()?.priority == 0)

    val dup = engine.install(packA.absolutePath)
    check("duplicate install rejected", !dup.ok && dup.err?.contains("already installed") == true, dup.err ?: "")

    // ---- pack B: same file, higher priority wins ----
    val packB = File(root, "PackB").apply { mkdirs() }
    File(packB, "manifest.json").writeText("""{"id":"packB","name":"Pack B"}""")
    File(packB, "package/textures/cars/jeep/epic/jeep_evil_epic").mkdirs()
    File(packB, "package/textures/cars/jeep/epic/jeep_evil_epic/chassis.png").writeText("PACK_B")

    val previewB = engine.validate(packB.absolutePath)
    check("validate ok", previewB.ok, previewB.err ?: "")
    check("validate predicts conflict win", previewB.conflictWinCount == 1, "got ${previewB.conflictWinCount}")

    val installB = engine.install(packB.absolutePath)
    check("install packB ok", installB.ok, installB.err ?: "")
    val afterB = File(prefixedDir, "textures/cars/jeep/epic/jeep_evil_epic/chassis.png").readText()
    check("packB (higher priority) owns the file", afterB == "PACK_B", "got $afterB")
    check("status reports a conflict", engine.status().conflictCount >= 1)

    // ---- reorder: give packA the higher priority ----
    val reorder = engine.changeOrder("packA", 5)
    check("changeOrder ok", reorder.ok, reorder.err ?: "")
    val afterReorder = File(prefixedDir, "textures/cars/jeep/epic/jeep_evil_epic/chassis.png").readText()
    check("packA takes the file back after reorder", afterReorder == "PACK_A", "got $afterReorder")

    // ---- uninstall packA: packB should be promoted from its stash ----
    val uninstallA = engine.uninstall("packA")
    check("uninstall packA ok", uninstallA.ok, uninstallA.err ?: "")
    val afterUninstallA = File(prefixedDir, "textures/cars/jeep/epic/jeep_evil_epic/chassis.png").readText()
    check("packB promoted after packA removed", afterUninstallA == "PACK_B", "got $afterUninstallA")

    // ---- uninstall packB: original package restored ----
    val uninstallB = engine.uninstall("packB")
    check("uninstall packB ok", uninstallB.ok, uninstallB.err ?: "")
    check("original package dir restored", gamePkgDir.isDirectory)
    check("prefixed dir gone", !prefixedDir.exists())
    check("tracker removed", !File(packagesDir, ".prism").exists())
    val indexRestored = readIndexJson(File(packagesDir, ".packages"))
    check("index name restored", entryFor(indexRestored, "remote_vehicle_paints_2.zip") != null)

    // ---- global JSON pack ----
    val packC = File(root, "PackC").apply { mkdirs() }
    File(packC, "manifest.json").writeText("""{"id":"packC","name":"Pack C"}""")
    File(packC, "package/json/events").mkdirs()
    File(packC, "package/json/events/spring.json").writeText("""[{"id":"spring_1"},{"id":"spring_2"}]""")
    File(content, "json/events").mkdirs()
    File(content, "json/events/spring.json").writeText("""[{"id":"base"}]""")

    val installC = engine.install(packC.absolutePath)
    check("global json install ok", installC.ok, installC.err ?: "")
    val merged = File(content, "json/events/spring.json")
    check("global json merged", merged.readText().contains("spring_2") && merged.readText().contains("base"), merged.readText())

    val uninstallC = engine.uninstall("packC")
    check("global json uninstall ok", uninstallC.ok, uninstallC.err ?: "")
    check("global json trimmed back", !merged.readText().contains("spring_2"), merged.readText())

    // ---- zip install with a wrapper directory ----
    val zipSource = File(root, "ZipPack").apply { mkdirs() }
    File(zipSource, "manifest.json").writeText("""{"id":"packZip","name":"Zip Pack"}""")
    File(zipSource, "package/textures/cars/jeep/epic/jeep_evil_epic").mkdirs()
    File(zipSource, "package/textures/cars/jeep/epic/jeep_evil_epic/chassis.png").writeText("ZIP")
    val zipFile = File(root, "ZipPack.zip")
    java.util.zip.ZipOutputStream(zipFile.outputStream()).use { zos ->
        zipSource.walkTopDown().filter { it.isFile }.forEach { f ->
            val name = "ZipPack/" + f.relativeTo(zipSource).invariantSeparatorsPath
            zos.putNextEntry(java.util.zip.ZipEntry(name))
            zos.write(f.readBytes())
            zos.closeEntry()
        }
    }
    val installZip = engine.install(zipFile.absolutePath)
    check("zip install ok", installZip.ok, installZip.err ?: "")
    check("zip temp dir cleaned", !File(root, ".prism_tmp_ZipPack").exists())
    check("zip pack installed", engine.status().packs.any { it.id == "packZip" })
    engine.uninstall("packZip")

    engine.close()

    println(if (failures == 0) "\nALL CHECKS PASSED" else "\n$failures CHECK(S) FAILED")
    if (failures != 0) System.exit(1)
}
