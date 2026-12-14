package org.vekendian.prism.core

import java.io.File

/**
 * Public API surface: install, uninstall, status, validate, changeOrder.
 * Handles .zip resolution (extract to a cache dir, clean up afterwards) and
 * delegates the real work to [PrismLoader] and [PrismBuilder].
 */
class PrismApi(
    private val paths: PrismPaths,
    private val fs: PrismFs,
    private val localFs: PrismFs,
    private val log: PrismLog,
    private val loader: PrismLoader,
    private val builder: PrismBuilder,
    /** App-private directory used for zip extraction and imports. */
    private val tempRoot: String
) {

    private class ResolvedPath {
        var path: String = ""
        var extracted: Boolean = false
        var tempDir: String? = null
        var err: String? = null
    }

    private fun resolvePackPath(packPath: String): ResolvedPath {
        val resolved = ResolvedPath()
        if (!packPath.lowercase().endsWith(".zip")) {
            resolved.path = packPath
            return resolved
        }

        log.log("resolvePackPath", "zip detected, extracting $packPath")

        val baseName = File(packPath).name.removeSuffix(".zip").removeSuffix(".ZIP")
        val tempDir = "$tempRoot/.prism_tmp_$baseName"

        // Always extract inside our own cache: a pack on /sdcard or a SAF
        // document can't be expanded next to the archive on modern Android.
        localFs.deleteRecursive(tempDir)
        if (!PrismLoader.extractZip(packPath, tempDir)) {
            resolved.err = "Failed to extract zip: $packPath"
            return resolved
        }
        log.log("resolvePackPath", "extracted to $tempDir")

        // "zip this folder" tools add a wrapper directory around manifest.json.
        if (!localFs.exists("$tempDir/manifest.json")) {
            val children = localFs.list(tempDir).map { File(it) }
            val dirs = children.filter { it.isDirectory }
            if (dirs.size == 1 && localFs.exists("${dirs[0].absolutePath}/manifest.json")) {
                log.log("resolvePackPath", "wrapper dir detected, descending into ${dirs[0].absolutePath}")
                resolved.path = dirs[0].absolutePath
                resolved.extracted = true
                resolved.tempDir = tempDir
                return resolved
            }
        }

        resolved.path = tempDir
        resolved.extracted = true
        resolved.tempDir = tempDir
        return resolved
    }

    private fun cleanup(tempDir: String?) {
        if (tempDir == null) return
        log.log("cleanupExtractedDir", "removing $tempDir")
        localFs.deleteRecursive(tempDir)
    }

    // ==================================================================
    // INSTALL
    // ==================================================================

    fun install(packPath: String, priority: Int = PrismBuilder.NO_PRIORITY): ApiResult {
        if (packPath.isEmpty()) return ApiResult(err = "packPath is required")

        val resolved = resolvePackPath(packPath)
        resolved.err?.let { return ApiResult(err = it) }

        val result = try {
            doInstall(resolved.path, priority)
        } catch (e: Exception) {
            log.error("Api.install", "crashed", e)
            ApiResult(err = e.message ?: "install crashed")
        } finally {
            fs.commit()
        }

        if (resolved.extracted) cleanup(resolved.tempDir)
        return result
    }

    private fun doInstall(resolvedPath: String, requestedPriority: Int): ApiResult {
        val manifest = loader.readManifest(resolvedPath)
            ?: return ApiResult(err = "Invalid or missing manifest.json in: $resolvedPath")

        val packId = manifest.optString("id")
        val packName = manifest.optString("name", packId)

        if (builder.readPrismFile().findInstalledPack(packId) != null) {
            return ApiResult(err = "Pack '$packId' is already installed")
        }

        log.log("Api.install", "reading .packages for $packId")
        val index = loader.readIndex() ?: return ApiResult(err = "Failed to read game index")

        log.log("Api.install", "scanning $resolvedPath")
        val scanned = loader.scanPack(resolvedPath, index, packId, dryRun = false)
            ?: return ApiResult(err = "No content found in pack")

        val totalFiles = scanned.values.sumOf { it.files.size }
        if (scanned.isEmpty()) return ApiResult(err = "No packages found in pack")
        if (totalFiles == 0) return ApiResult(err = "Package folders found but contain no files")

        log.log("Api.install", "installing $packId (${scanned.size} pkg, $totalFiles files)")

        val installResult = builder.installPack(index, scanned, packId, requestedPriority)

        return ApiResult(
            ok = installResult.ok,
            err = installResult.err,
            packId = packId,
            packName = packName,
            packageCount = scanned.size,
            totalFiles = totalFiles,
            perPackage = installResult.perPackage,
            indexWritten = installResult.indexWritten
        )
    }

    // ==================================================================
    // UNINSTALL
    // ==================================================================

    fun uninstall(packId: String): ApiResult {
        if (packId.isEmpty()) return ApiResult(err = "packId is required")

        return try {
            log.log("Api.uninstall", "reading .packages for $packId")
            val index = loader.readIndex() ?: return ApiResult(err = "Failed to read game index")
            val result = builder.uninstallPack(index, packId)
            ApiResult(
                ok = result.ok,
                err = result.err,
                perPackage = result.perPackage,
                indexWritten = result.indexWritten
            )
        } catch (e: Exception) {
            log.error("Api.uninstall", "crashed", e)
            ApiResult(err = e.message ?: "uninstall crashed")
        } finally {
            fs.commit()
        }
    }

    // ==================================================================
    // STATUS
    // ==================================================================

    fun status(): ApiResult {
        val prism = builder.readPrismFile()
        val packsById = LinkedHashMap<String, StatusPack>()

        fun record(packRecord: PrismTracker.PackRecord, ownerName: String) {
            val statusPack = packsById.getOrPut(packRecord.id) {
                StatusPack(id = packRecord.id, priority = packRecord.priority)
            }
            if (statusPack.priority != packRecord.priority) statusPack.priorityMismatch = true
            if (!statusPack.packages.contains(ownerName)) statusPack.packages.add(ownerName)
        }

        for ((name, entry) in prism.packages) entry.packs.forEach { record(it, name) }
        for ((name, bucket) in prism.globalJson) bucket.packs.forEach { record(it, name) }

        val packs = packsById.values.sortedWith(
            compareByDescending<StatusPack> { it.priority }.thenBy { it.id }
        )
        packs.forEach { it.packageCount = it.packages.size }

        val conflictCount = prism.conflicts.values.sumOf { it.size }

        return ApiResult(ok = true, packs = packs, conflictCount = conflictCount)
    }

    // ==================================================================
    // VALIDATE
    // ==================================================================

    fun validate(packPath: String, priority: Int = PrismBuilder.NO_PRIORITY): ApiResult {
        if (packPath.isEmpty()) return ApiResult(err = "packPath is required")

        val resolved = resolvePackPath(packPath)
        resolved.err?.let { return ApiResult(err = it) }

        val result = try {
            doValidate(resolved.path, priority)
        } catch (e: Exception) {
            log.error("Api.validate", "crashed", e)
            ApiResult(err = e.message ?: "validate crashed")
        }

        if (resolved.extracted) cleanup(resolved.tempDir)
        return result
    }

    private fun doValidate(resolvedPath: String, requestedPriority: Int): ApiResult {
        val manifest = loader.readManifest(resolvedPath)
            ?: return ApiResult(err = "Invalid or missing manifest.json in: $resolvedPath")

        val packId = manifest.optString("id")
        val packName = manifest.optString("name", packId)

        val prism = builder.readPrismFile()
        val installed = prism.findInstalledPack(packId)

        log.log("Api.validate", "reading .packages for $packId")
        val index = loader.readIndex() ?: return ApiResult(err = "Failed to read game index")

        log.log("Api.validate", "dry-run scanning $resolvedPath")
        val scanned = loader.scanPack(resolvedPath, index, packId, dryRun = true)
            ?: return ApiResult(err = "No content found in pack")

        val usePriority = if (requestedPriority == PrismBuilder.NO_PRIORITY) {
            builder.defaultPriority(prism, scanned)
        } else {
            requestedPriority
        }

        var totalFiles = 0
        var mergeCount = 0
        var soloCount = 0
        var alreadyOwned = 0
        var winCount = 0
        var loseCount = 0
        var globalJsonCount = 0

        for ((pkgName, scannedPackage) in scanned) {
            for (outcome in builder.predictApply(prism, pkgName, scannedPackage.files, packId, usePriority)) {
                totalFiles++
                when (outcome.kind) {
                    "merge" -> mergeCount++
                    "solo" -> soloCount++
                    "already_owned" -> alreadyOwned++
                    "conflict_win" -> winCount++
                    "conflict_lose" -> loseCount++
                    "global_json_merge" -> globalJsonCount++
                }
            }
        }

        return ApiResult(
            ok = true,
            packId = packId,
            packName = packName,
            alreadyInstalled = installed != null,
            priorityUsed = usePriority,
            packageCount = scanned.size,
            totalFiles = totalFiles,
            mergeCount = mergeCount,
            soloCount = soloCount,
            alreadyOwnedCount = alreadyOwned,
            conflictWinCount = winCount,
            conflictLoseCount = loseCount,
            globalJsonMergeCount = globalJsonCount
        )
    }

    // ==================================================================
    // CHANGE ORDER
    // ==================================================================

    fun changeOrder(packId: String, newPriority: Int): ApiResult {
        if (packId.isEmpty()) return ApiResult(err = "packId is required")

        return try {
            log.log("Api.changeOrder", "reading .packages for $packId")
            val index = loader.readIndex() ?: return ApiResult(err = "Failed to read game index")
            val result = builder.changeOrder(index, packId, newPriority)
            ApiResult(
                ok = result.ok,
                err = result.err,
                perPackage = result.perPackage,
                indexWritten = result.indexWritten,
                changedPackageCount = result.perPackage.values.count { it }
            )
        } catch (e: Exception) {
            log.error("Api.changeOrder", "crashed", e)
            ApiResult(err = e.message ?: "reorder crashed")
        } finally {
            fs.commit()
        }
    }
}
