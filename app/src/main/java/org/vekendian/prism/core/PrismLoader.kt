package org.vekendian.prism.core

import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/**
 * Reads the game's encrypted `.packages` index, reads pack manifests, and
 * scans a pack's three supported layouts into game-package buckets.
 *
 * [fs] is the game's filesystem (root or local); [localFs] is always the app's
 * own view of disk, which is where the user's mod pack lives.
 */
class PrismLoader(
    private val paths: PrismPaths,
    private val fs: PrismFs,
    private val localFs: PrismFs,
    private val log: PrismLog
) {

    // ==================================================================
    // INDEX
    // ==================================================================

    fun readIndex(): GameIndex? {
        val tag = "readIndex"
        log.log(tag, "start, path=${paths.INDEX}")

        if (!fs.exists(paths.INDEX)) {
            log.log(tag, "index file not found")
            return null
        }
        if (fs.size(paths.INDEX) <= 0) {
            log.log(tag, "index file is empty")
            return null
        }

        val encrypted = fs.readBytes(paths.INDEX)
        if (encrypted == null) {
            log.log(tag, "cannot read index bytes")
            return null
        }

        val decrypted = Crypto.decrypt(encrypted, gamestatus = false)
        if (decrypted == null) {
            log.log(tag, "decrypt failed")
            return null
        }
        log.log(tag, "decrypted ok (iv offset ${decrypted.meta.ivPos}, compressed=${decrypted.meta.compressed})")

        var text = String(decrypted.data, Charsets.UTF_8)
        log.log(tag, "read ${text.length} chars")

        // The first plaintext block can be garbled by the header/IV layout, so
        // if the document does not parse as-is, rebuild it from the first
        // intact key. Parsing first matters: key order is not guaranteed, and
        // rebuilding unconditionally would drop everything before the marker.
        var decoded = tryParse(text)
        if (decoded == null) {
            val cleanStart = text.indexOf("\"list_updated\"")
            if (cleanStart < 0) {
                log.log(tag, "could not locate clean JSON start")
                return null
            }
            if (cleanStart > 0) {
                log.log(tag, "discarding corrupted header (${cleanStart - 1} chars)")
                text = "{ " + text.substring(cleanStart)
            }
            decoded = tryParse(text)
            if (decoded == null) {
                log.log(tag, "json decode failed after repair")
                return null
            }
        }

        val packageList = decoded.optJSONArray("packages")
        if (packageList == null) {
            log.log(tag, "unexpected .packages shape, no 'packages' array")
            return null
        }

        log.log(tag, "found ${packageList.length()} package entries")

        val index = GameIndex(
            list = packageList,
            raw = decoded,
            cryptoMeta = decrypted.meta,
            lastAssetUpdated = decoded.optLong("last_asset_updated", 0),
            listUpdated = decoded.optLong("list_updated", 0),
            originalSize = text.length
        )
        index.buildByNameMap()
        return index
    }

    private fun tryParse(text: String): JSONObject? = try {
        JSONObject(text)
    } catch (e: Exception) {
        null
    }

    // ==================================================================
    // MANIFEST
    // ==================================================================

    fun readManifest(packPath: String): JSONObject? {
        val content = localFs.readText("$packPath/manifest.json") ?: return null
        return try {
            val manifest = JSONObject(content)
            if (manifest.has("id")) manifest else null
        } catch (e: Exception) {
            null
        }
    }

    // ==================================================================
    // SCAN
    // ==================================================================

    private fun listFilesRecursive(dirPath: String, basePath: String): List<ScannedFile> {
        val files = mutableListOf<ScannedFile>()
        for (child in localFs.list(dirPath)) {
            val file = File(child)
            if (file.isDirectory) {
                files.addAll(listFilesRecursive(child, basePath))
            } else {
                var relPath = child.substring(basePath.length)
                if (relPath.startsWith("/")) relPath = relPath.substring(1)
                files.add(ScannedFile(child, relPath))
            }
        }
        return files
    }

    private class ResolveResult {
        var matched = 0
        var fellBack = 0
        var globalJson = 0
        var copyFailed = false
    }

    /**
     * Routes `package/` and flat-layout files: global JSON first, then a match
     * against the game's own file lists, then a fallback package bucket.
     */
    private fun resolveFlatFiles(
        files: List<ScannedFile>,
        pathToPackage: Map<String, String>,
        fallbackName: String,
        fallbackGameDir: String,
        dryRun: Boolean,
        packages: MutableMap<String, ScannedPackage>
    ): ResolveResult {
        val result = ResolveResult()

        for (file in files) {
            val relPath = file.relativePath

            val globalBucket = PrismPaths.globalJsonBucketFor(relPath)
            if (globalBucket != null) {
                result.globalJson++
                packages.getOrPut(globalBucket) { ScannedPackage() }.files.add(file)
                continue
            }

            val matchedPackage = pathToPackage[relPath]
            if (matchedPackage != null) {
                result.matched++
                packages.getOrPut(matchedPackage) { ScannedPackage() }.files.add(file)
            } else {
                result.fellBack++
                if (!dryRun) {
                    val destPath = "$fallbackGameDir/$relPath"
                    if (!fs.copyFromLocal(file.absolutePath, destPath)) {
                        log.log("scanPack", "FAILED to materialize fallback file $relPath")
                        result.copyFailed = true
                        continue
                    }
                }
                packages.getOrPut(fallbackName) { ScannedPackage() }.files.add(file)
            }
        }

        return result
    }

    /**
     * Scans a mod pack into `gamePackage -> files`.
     * Returns null when nothing usable was found.
     */
    fun scanPack(
        packPath: String,
        index: GameIndex?,
        packId: String,
        dryRun: Boolean
    ): Map<String, ScannedPackage>? {
        log.log("scanPack", "start, packPath=$packPath, dryRun=$dryRun")

        val packages = LinkedHashMap<String, ScannedPackage>()
        var sawAnyDir = false
        var anyCopyFailed = false

        // 1. Legacy real-structure layout: packages/<realPackageName>/...
        val packagesDir = "$packPath/packages"
        if (localFs.isDirectory(packagesDir)) {
            for (entry in localFs.list(packagesDir)) {
                val dir = File(entry)
                if (!dir.isDirectory) continue
                sawAnyDir = true
                val packageName = dir.name
                val bucket = packages.getOrPut(packageName) { ScannedPackage() }
                bucket.files.addAll(listFilesRecursive(entry, entry))
                log.log("scanPack", "$packageName -> ${bucket.files.size} files (real structure)")
            }
        }

        val pathToPackage = index?.buildPathToPackageMap()
        val fallbackName = "${packId.ifEmpty { "unknown" }}.zip"
        val fallbackGameDir = paths.PACKAGES + fallbackName

        // 2. Primary layout: package/ (singular)
        val packageDir = "$packPath/package"
        if (localFs.isDirectory(packageDir)) {
            sawAnyDir = true
            val pkgFiles = listFilesRecursive(packageDir, packageDir)
            if (pathToPackage != null) {
                val rr = resolveFlatFiles(pkgFiles, pathToPackage, fallbackName, fallbackGameDir, dryRun, packages)
                if (rr.copyFailed) anyCopyFailed = true
                log.log(
                    "scanPack",
                    "package/ scan: ${pkgFiles.size} files, ${rr.matched} matched, " +
                        "${rr.fellBack} fell back, ${rr.globalJson} global JSON"
                )
            }
        }

        // 3. Flat layout: files at the pack root
        if (pathToPackage != null) {
            var flatDirs = 0
            var flatFiles = 0
            for (entry in localFs.list(packPath)) {
                val name = File(entry).name
                if (name in RESERVED_ROOT_NAMES || name.startsWith(".")) continue
                if (!File(entry).isDirectory) continue
                sawAnyDir = true
                flatDirs++
                val found = listFilesRecursive(entry, packPath)
                flatFiles += found.size
                val rr = resolveFlatFiles(found, pathToPackage, fallbackName, fallbackGameDir, dryRun, packages)
                if (rr.copyFailed) anyCopyFailed = true
            }
            if (flatDirs > 0) log.log("scanPack", "flat scan: $flatDirs dirs, $flatFiles files")
        }

        if (anyCopyFailed) {
            log.log("scanPack", "failed to materialize one or more fallback files")
            return null
        }
        if (!sawAnyDir && packages.isEmpty()) {
            log.log("scanPack", "no content found in any layout")
            return null
        }

        log.log("scanPack", "done, ${packages.size} package(s)")
        return packages
    }

    companion object {
        private val RESERVED_ROOT_NAMES = setOf(
            "packages", "package", "manifest.json", "README.md", "CHANGELOG.md"
        )

        /** Extracts a local .zip into a local directory. */
        fun extractZip(zipPath: String, destDir: String): Boolean {
            return try {
                extractZipInner(zipPath, destDir)
            } catch (e: Exception) {
                false
            }
        }

        private fun extractZipInner(zipPath: String, destDir: String): Boolean {
            val dest = File(destDir)
            if (!dest.isDirectory && !dest.mkdirs()) return false

            FileInputStream(zipPath).use { fis ->
                ZipInputStream(fis).use { zis ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        val entryName = entry.name
                        if (entryName.endsWith("/")) {
                            zis.closeEntry()
                            continue
                        }
                        val outFile = File(destDir, entryName)
                        outFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val read = zis.read(buffer)
                                if (read <= 0) break
                                fos.write(buffer, 0, read)
                            }
                            fos.flush()
                        }
                        zis.closeEntry()
                    }
                }
            }
            return true
        }
    }
}
