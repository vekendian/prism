package org.vekendian.prism.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Installs, uninstalls and reorders mod packs.
 *
 * Model: every game package a pack touches is renamed `prism_<name>` and its
 * files are owned by exactly one pack at a time. When two packs want the same
 * relative path the higher priority wins and the loser is stashed under
 * `.prism_stash/` so a later reorder can promote it without re-downloading.
 */
class PrismBuilder(
    private val paths: PrismPaths,
    private val fs: PrismFs,
    private val localFs: PrismFs,
    private val log: PrismLog
) {

    class InstallResult {
        var ok = false
        var err: String? = null
        val perPackage = LinkedHashMap<String, Boolean>()
        var indexWritten = false
    }

    class PredictResult {
        var relativePath: String = ""
        var kind: String = ""
        var addedCount: Int = 0
        var opponent: String? = null
        var opponentPriority: Int = -1
    }

    // ==================================================================
    // .prism TRACKING FILE
    // ==================================================================

    fun readPrismFile(): PrismTracker {
        val path = paths.PACKAGES + PrismPaths.PRISM_FILE_NAME
        return PrismTracker.fromJson(fs.readText(path))
    }

    fun writePrismFile(prism: PrismTracker): Boolean {
        val path = paths.PACKAGES + PrismPaths.PRISM_FILE_NAME
        if (prism.isEmpty()) {
            fs.delete(path)
            log.log("writePrismFile", "nothing tracked, removed $path")
            return true
        }
        return fs.writeText(path, prism.toJson())
    }

    // ==================================================================
    // PREFIXING
    // ==================================================================

    /**
     * Renames a game package to its `prism_` form on first touch.
     * @return [prefixedName, gamePackageDir] or null on failure.
     */
    fun ensurePrefixed(index: GameIndex, originalPackageName: String, prism: PrismTracker): Pair<String, String>? {
        // Callers can hand us a name the game index already reports as
        // prefixed (it is rewritten after the first install), so normalise
        // before touching anything: tracker keys and stash paths are always
        // the original game package name.
        val original = PrismPaths.originalName(originalPackageName)

        prism.packages[original]?.let { existing ->
            return existing.prefixedName to (paths.PACKAGES + existing.prefixedName)
        }

        val prefixed = PrismPaths.prefixedName(original)
        val srcDir = paths.PACKAGES + original
        val destDir = paths.PACKAGES + prefixed

        if (srcDir == destDir) {
            // Would copy the directory onto itself and then delete it.
            log.log("ensurePrefixed", "refusing to prefix an already-prefixed package: $srcDir")
            return null
        }

        if (!fs.exists(srcDir)) {
            // The package is renamed but .prism was lost or reset. Adopt the
            // existing prefixed directory instead of failing the install.
            if (fs.exists(destDir)) {
                prism.packages[original] = PrismTracker.PackageEntry(prefixed)
                log.log("ensurePrefixed", "adopted already-prefixed package $prefixed")
                return prefixed to destDir
            }
            log.log("ensurePrefixed", "package directory does not exist: $srcDir")
            return null
        }

        if (!fs.copyRecursive(srcDir, destDir)) {
            fs.deleteRecursive(destDir)
            log.log("ensurePrefixed", "failed to copy $originalPackageName -> $prefixed")
            return null
        }

        if (!fs.deleteRecursive(srcDir)) {
            log.log("ensurePrefixed", "failed to delete $srcDir, rolling back")
            fs.deleteRecursive(destDir)
            return null
        }

        index.byName[originalPackageName]?.let { entry ->
            entry.put("name", prefixed)
            index.byName[prefixed] = entry
            index.byName.remove(originalPackageName)
        }

        prism.packages[originalPackageName] = PrismTracker.PackageEntry(prefixed)
        log.log("ensurePrefixed", "$originalPackageName -> $prefixed")
        return prefixed to destDir
    }

    // ==================================================================
    // PACKAGE ENTRY REBUILD
    // ==================================================================

    /** Recomputes a package's file list and checksum from what is on disk. */
    fun rebuildPackageEntry(
        packageName: String,
        gamePackageDir: String,
        existingEntry: JSONObject?
    ): JSONObject {
        val filelist = mutableListOf<String>()
        walkForFilelist(gamePackageDir, gamePackageDir, filelist)
        filelist.sort()

        // Hash in one batch: in root mode this is a single shell round trip
        // instead of one per file.
        val absolutePaths = filelist.map { "$gamePackageDir/$it" }
        val hashes = fs.md5Many(absolutePaths)
        val combined = StringBuilder()
        for (i in filelist.indices) {
            combined.append(hashes[absolutePaths[i]] ?: filelist[i])
        }
        val checksum = Crypto.md5Hex(combined.toString())
        val now = System.currentTimeMillis() / 1000L

        if (existingEntry != null) {
            existingEntry.put("filelist", JSONArray(filelist))
            existingEntry.put("checksum", checksum)
            existingEntry.put("updated", now)
            log.log("rebuildPackageEntry", "$packageName -> ${filelist.size} files")
            return existingEntry
        }

        log.log("rebuildPackageEntry", "$packageName -> ${filelist.size} files (new entry)")
        return JSONObject().apply {
            put("name", packageName)
            put("checksum", checksum)
            put("filelist", JSONArray(filelist))
            put("updated", now)
            put("safeStartupCount", 0)
        }
    }

    private fun walkForFilelist(path: String, base: String, filelist: MutableList<String>) {
        for (child in fs.list(path)) {
            val name = File(child).name
            if (name.startsWith(".checksum_tmp") || name.startsWith(".packages_")) continue
            if (fs.isDirectory(child)) {
                walkForFilelist(child, base, filelist)
            } else {
                filelist.add(child.substring(base.length + 1))
            }
        }
    }

    /** Re-encrypts and writes `.packages`. */
    fun writeIndex(index: GameIndex, skipSizeCheck: Boolean): Boolean {
        val meta = index.cryptoMeta
        if (meta == null) {
            log.log("writeIndex", "cryptoMeta missing")
            return false
        }

        index.raw.put("list_updated", System.currentTimeMillis() / 1000L)
        if (index.lastAssetUpdated != 0L) {
            index.raw.put("last_asset_updated", index.lastAssetUpdated)
        }
        index.raw.put("packages", index.list)

        val encoded = index.raw.toString()
        log.log("writeIndex", "encoded ${encoded.length} chars")

        if (!skipSizeCheck && index.originalSize > 0 && encoded.length < index.originalSize * 0.8) {
            log.log("writeIndex", "ABORTING - size suspiciously smaller than the original")
            return false
        }

        val encrypted = Crypto.encrypt(encoded.toByteArray(Charsets.UTF_8), meta)
        if (encrypted == null) {
            log.log("writeIndex", "encrypt failed")
            return false
        }
        if (!fs.writeBytes(paths.INDEX, encrypted)) {
            log.log("writeIndex", "cannot write index")
            return false
        }

        log.log("writeIndex", "wrote ${index.list.length()} entries")
        return true
    }

    // ==================================================================
    // APPLY
    // ==================================================================

    private fun findPackRecord(entry: PrismTracker.PackageEntry, packId: String): PrismTracker.PackRecord? =
        entry.packs.firstOrNull { it.id == packId }

    /** Applies one pack's files for one real game package. */
    fun applyPackToPackage(
        index: GameIndex,
        prism: PrismTracker,
        originalPackageName: String,
        packFiles: List<ScannedFile>,
        packId: String,
        priority: Int
    ): Boolean {
        log.log(
            "applyPackToPackage",
            "$originalPackageName, ${packFiles.size} files, pack=$packId, priority=$priority"
        )

        val packageKey = PrismPaths.originalName(originalPackageName)
        val (_, gamePackageDir) = ensurePrefixed(index, packageKey, prism) ?: return false
        val pkgEntry = prism.packages[packageKey] ?: return false

        val packRecord = findPackRecord(pkgEntry, packId) ?: PrismTracker.PackRecord(packId, priority).also {
            pkgEntry.packs.add(it)
        }
        packRecord.priority = priority

        val conflictsForPkg = prism.conflicts.getOrPut(packageKey) { LinkedHashMap() }

        for (file in packFiles) {
            val relPath = file.relativePath
            val destPath = "$gamePackageDir/$relPath"

            if (tryJsonMerge(file, destPath, packRecord, relPath, "applyPackToPackage")) continue

            // Solo copy with conflict resolution.
            var existingOwner: String? = null
            for (record in pkgEntry.packs) {
                if (record.id == packId) continue
                if (record.soloFiles.contains(relPath)) {
                    existingOwner = record.id
                    break
                }
            }

            if (existingOwner == null && !conflictsForPkg.containsKey(relPath)) {
                if (!fs.copyFromLocal(file.absolutePath, destPath)) return false
                packRecord.soloFiles.add(relPath)
                continue
            }

            val conflict = conflictsForPkg.getOrPut(relPath) {
                PrismTracker.Conflict(existingOwner).also {
                    if (existingOwner != null) log.log("applyPackToPackage", "$relPath already owned by $existingOwner")
                }
            }

            // Stash the current owner once, before anyone else takes the file.
            if (existingOwner != null && conflict.contenders.isEmpty()) {
                val ownerPriority = pkgEntry.packs.firstOrNull { it.id == existingOwner }?.priority ?: 0
                val stashPath = stashPath(existingOwner, packageKey, relPath)
                if (fs.copy(destPath, stashPath)) {
                    conflict.contenders.add(PrismTracker.Contender(existingOwner, ownerPriority, stashPath))
                }
                pkgEntry.packs.firstOrNull { it.id == existingOwner }?.soloFiles?.remove(relPath)
            }

            var incomingWins = true
            var ownerPriority = -1
            val owner = conflict.owner
            if (owner != null) {
                ownerPriority = pkgEntry.packs.firstOrNull { it.id == owner }?.priority ?: -1
                if (ownerPriority >= priority) incomingWins = false
            }

            if (incomingWins) {
                if (owner != null && owner != packId && conflict.contenders.none { it.id == owner }) {
                    val stashPath = stashPath(owner, packageKey, relPath)
                    if (fs.copy(destPath, stashPath)) {
                        conflict.contenders.add(PrismTracker.Contender(owner, ownerPriority, stashPath))
                    }
                }
                if (!fs.copyFromLocal(file.absolutePath, destPath)) return false
                conflict.owner = packId
                conflict.contenders.removeAll { it.id == packId }
                packRecord.soloFiles.add(relPath)
            } else {
                val stashPath = stashPath(packId, packageKey, relPath)
                if (fs.copyFromLocal(file.absolutePath, stashPath)) {
                    conflict.contenders.removeAll { it.id == packId }
                    conflict.contenders.add(PrismTracker.Contender(packId, priority, stashPath))
                }
            }
        }

        if (!writePrismFile(prism)) {
            log.log("applyPackToPackage", "applied files but failed to write .prism")
            return false
        }
        return true
    }

    /** Merges a JSON array pack file into the destination; true when consumed. */
    private fun tryJsonMerge(
        file: ScannedFile,
        destPath: String,
        packRecord: PrismTracker.PackRecord,
        trackedPath: String,
        tag: String
    ): Boolean {
        if (!file.relativePath.endsWith(".json")) return false
        val packContent = localFs.readText(file.absolutePath) ?: return false
        val mergeArray = try {
            JSONArray(packContent)
        } catch (e: Exception) {
            return false // not an array: treat as a plain file copy
        }

        val base = try {
            fs.readText(destPath)?.let { JSONArray(it) } ?: JSONArray()
        } catch (e: Exception) {
            JSONArray()
        }

        val merged = JSONArray()
        try {
            for (i in 0 until base.length()) merged.put(base.get(i))
            for (i in 0 until mergeArray.length()) merged.put(mergeArray.get(i))
        } catch (e: Exception) {
            log.log(tag, "JSON merge failed for ${file.relativePath}: ${e.message}")
            return false
        }

        if (!fs.writeText(destPath, merged.toString())) return false
        packRecord.mergeFiles[trackedPath] = mergeArray.length()
        log.log(
            tag,
            "${file.relativePath} merged, +${mergeArray.length()} entries " +
                "(${base.length()} -> ${merged.length()})"
        )
        return true
    }

    private fun stashPath(packId: String, originalPackageName: String, relPath: String): String =
        paths.PACKAGES + PrismPaths.PRISM_STASH_DIR + "/$packId/$originalPackageName/$relPath"

    /** Writes global JSON (events/seasons/shop) into the game's shared dirs. */
    fun applyGlobalJson(
        prism: PrismTracker,
        bucketKey: String,
        packFiles: List<ScannedFile>,
        packId: String,
        priority: Int
    ): Boolean {
        log.log("applyGlobalJson", "$bucketKey, ${packFiles.size} files, pack=$packId")

        val targetDir = paths.globalJsonTargetDir(bucketKey) ?: return false
        val stripPrefix = PrismPaths.globalJsonStripPrefix(bucketKey) ?: return false

        val bucket = prism.globalJson.getOrPut(bucketKey) { PrismTracker.GlobalJsonBucket() }
        val packRecord = bucket.packs.firstOrNull { it.id == packId }
            ?: PrismTracker.PackRecord(packId, priority).also { bucket.packs.add(it) }
        packRecord.priority = priority

        for (file in packFiles) {
            val targetRelPath = file.relativePath.substring(stripPrefix.length)
            val destPath = "$targetDir/$targetRelPath"

            if (tryJsonMerge(file, destPath, packRecord, targetRelPath, "applyGlobalJson")) continue

            if (!fs.copyFromLocal(file.absolutePath, destPath)) return false
            packRecord.soloFiles.add(targetRelPath)
            log.log("applyGlobalJson", "${file.relativePath} -> $destPath")
        }

        if (!writePrismFile(prism)) return false
        log.log("applyGlobalJson", "done, ${packFiles.size} file(s) into $bucketKey")
        return true
    }

    private fun dirHasAnyFile(path: String): Boolean {
        if (!fs.isDirectory(path)) return false
        for (child in fs.list(path)) {
            if (fs.isDirectory(child)) {
                if (dirHasAnyFile(child)) return true
            } else {
                return true
            }
        }
        return false
    }

    // ==================================================================
    // REMOVE
    // ==================================================================

    fun removePackFromPackage(
        index: GameIndex,
        prism: PrismTracker,
        originalPackageName: String,
        packId: String
    ): Boolean {
        val packageKey = PrismPaths.originalName(originalPackageName)
        val pkgEntry = prism.packages[packageKey] ?: return false
        val gamePackageDir = paths.PACKAGES + pkgEntry.prefixedName

        val packRecord = pkgEntry.packs.firstOrNull { it.id == packId } ?: return false

        for (relPath in packRecord.soloFiles.toList()) {
            fs.delete("$gamePackageDir/$relPath")
            pruneEmptyParents(gamePackageDir, relPath)
            log.log("removePackFromPackage", "deleted solo file $relPath")
        }

        val conflictsForPkg = prism.conflicts[packageKey]
        if (conflictsForPkg != null) {
            for (relPath in conflictsForPkg.keys.toList()) {
                val conflict = conflictsForPkg[relPath] ?: continue
                val wasOwner = packId == conflict.owner
                val wasContender = conflict.contenders.any { it.id == packId }
                if (!wasOwner && !wasContender) continue

                val destPath = "$gamePackageDir/$relPath"

                if (wasOwner) {
                    val best = conflict.contenders.maxByOrNull { it.priority }
                    if (best == null) {
                        fs.delete(destPath)
                    } else {
                        if (!fs.copy(best.stashPath, destPath)) {
                            log.log("removePackFromPackage", "failed to promote ${best.id} for $relPath")
                            return false
                        }
                        fs.delete(best.stashPath)
                        conflict.contenders.remove(best)
                        conflict.owner = best.id
                        pkgEntry.packs.firstOrNull { it.id == best.id }?.soloFiles?.add(relPath)
                    }
                }

                conflict.contenders.removeAll { it.id == packId }
                if (conflict.owner == packId) conflict.owner = null
                if (conflict.owner == null && conflict.contenders.isEmpty()) {
                    conflictsForPkg.remove(relPath)
                }
            }
            if (conflictsForPkg.isEmpty()) prism.conflicts.remove(packageKey)
        }

        pkgEntry.packs.removeAll { it.id == packId }

        if (pkgEntry.packs.isEmpty()) {
            if (!restoreOriginalPackage(index, prism, packageKey)) {
                log.log("removePackFromPackage", "WARNING failed to restore original name for $originalPackageName")
            }
        } else {
            // Defensive: a stale tracker entry with an empty directory on disk
            // still needs its original name back.
            val gamePkgDir = paths.PACKAGES + pkgEntry.prefixedName
            if (!dirHasAnyFile(gamePkgDir)) {
                log.log(
                    "removePackFromPackage",
                    "WARNING $originalPackageName still lists ${pkgEntry.packs.size} pack(s) but " +
                        "${pkgEntry.prefixedName} has no files left - restoring original name"
                )
                pkgEntry.packs.clear()
                if (!restoreOriginalPackage(index, prism, packageKey)) {
                    log.log("removePackFromPackage", "WARNING failed to restore original name for $originalPackageName")
                }
            }
        }

        return true
    }

    fun removeGlobalJson(prism: PrismTracker, bucketKey: String, packId: String): Boolean {
        val bucket = prism.globalJson[bucketKey] ?: return true
        val packRecord = bucket.packs.firstOrNull { it.id == packId } ?: return true

        val targetDir = paths.globalJsonTargetDir(bucketKey)
        if (targetDir != null) {
            for (relPath in packRecord.soloFiles.toList()) {
                fs.delete("$targetDir/$relPath")
                pruneEmptyParents(targetDir, relPath)
                log.log("removeGlobalJson", "deleted solo file $relPath")
            }

            for ((relPath, addedCount) in packRecord.mergeFiles) {
                val destPath = "$targetDir/$relPath"
                val content = fs.readText(destPath)
                if (content == null) {
                    log.log("removeGlobalJson", "WARNING missing $destPath")
                    continue
                }
                try {
                    val decoded = JSONArray(content)
                    val keep = maxOf(0, decoded.length() - addedCount)
                    val trimmed = JSONArray()
                    for (i in 0 until keep) trimmed.put(decoded.get(i))
                    fs.writeText(destPath, trimmed.toString())
                    log.log("removeGlobalJson", "$relPath trimmed $addedCount")
                } catch (e: Exception) {
                    log.log("removeGlobalJson", "WARNING could not decode $destPath")
                }
            }
        }

        bucket.packs.remove(packRecord)
        if (bucket.packs.isEmpty()) prism.globalJson.remove(bucketKey)
        return true
    }

    private fun pruneEmptyParents(baseDir: String, relPath: String) {
        var dirPart = relPath.substringBeforeLast('/', "")
        while (dirPart.isNotEmpty()) {
            val absDir = "$baseDir/$dirPart"
            if (!fs.isDirectory(absDir)) return
            if (fs.list(absDir).isNotEmpty()) return
            fs.delete(absDir)
            log.log("pruneEmptyParents", "removed empty dir $dirPart")
            dirPart = dirPart.substringBeforeLast('/', "")
        }
    }

    private fun restoreOriginalPackage(index: GameIndex, prism: PrismTracker, originalPackageName: String): Boolean {
        val pkgEntry = prism.packages[originalPackageName] ?: return true
        val prefixedDir = paths.PACKAGES + pkgEntry.prefixedName
        val originalDir = paths.PACKAGES + originalPackageName

        if (fs.exists(originalDir)) fs.deleteRecursive(originalDir)

        var renameWorked = fs.rename(prefixedDir, originalDir) &&
            fs.exists(originalDir) && !fs.exists(prefixedDir)

        if (!renameWorked) {
            log.log("restoreOriginalPackage", "rename did not work, falling back to copy+delete")
            if (fs.exists(originalDir)) fs.deleteRecursive(originalDir)
            if (!fs.copyRecursive(prefixedDir, originalDir)) return false
            if (!fs.deleteRecursive(prefixedDir)) {
                fs.deleteRecursive(originalDir)
                return false
            }
            renameWorked = fs.exists(originalDir) && !fs.exists(prefixedDir)
            if (!renameWorked) {
                log.log("restoreOriginalPackage", "copy+delete finished but filesystem state is wrong")
                return false
            }
        }

        index.byName[pkgEntry.prefixedName]?.let { entry ->
            entry.put("name", originalPackageName)
            index.byName[originalPackageName] = entry
            index.byName.remove(pkgEntry.prefixedName)
        }

        prism.packages.remove(originalPackageName)
        prism.conflicts.remove(originalPackageName)
        log.log("restoreOriginalPackage", "${pkgEntry.prefixedName} -> $originalPackageName")
        return true
    }

    // ==================================================================
    // PRIORITY
    // ==================================================================

    fun defaultPriority(prism: PrismTracker, scannedPack: Map<String, ScannedPackage>): Int {
        var highest = -1
        for (pkgName in scannedPack.keys) {
            prism.packages[pkgName]?.packs?.forEach { highest = maxOf(highest, it.priority) }
            prism.globalJson[pkgName]?.packs?.forEach { highest = maxOf(highest, it.priority) }
        }
        return highest + 1
    }

    // ==================================================================
    // PREDICT (dry run)
    // ==================================================================

    fun predictApply(
        prism: PrismTracker,
        originalPackageName: String,
        packFiles: List<ScannedFile>,
        packId: String,
        priority: Int
    ): List<PredictResult> {
        val results = mutableListOf<PredictResult>()

        if (PrismPaths.isGlobalJsonKey(originalPackageName)) {
            for (file in packFiles) {
                val result = PredictResult()
                result.relativePath = file.relativePath
                result.kind = "global_json_merge"
                if (file.relativePath.endsWith(".json")) {
                    localFs.readText(file.absolutePath)?.let { content ->
                        try {
                            result.addedCount = JSONArray(content).length()
                        } catch (e: Exception) {
                            // not an array
                        }
                    }
                }
                results.add(result)
            }
            return results
        }

        val packageKey = PrismPaths.originalName(originalPackageName)
        val pkgEntry = prism.packages[packageKey]
        val packs = pkgEntry?.packs ?: emptyList()
        val conflictsForPkg = prism.conflicts[packageKey]

        for (file in packFiles) {
            val relPath = file.relativePath
            val result = PredictResult()
            result.relativePath = relPath

            var mergeCount = -1
            if (relPath.endsWith(".json")) {
                localFs.readText(file.absolutePath)?.let { content ->
                    try {
                        mergeCount = JSONArray(content).length()
                    } catch (e: Exception) {
                        // not an array
                    }
                }
            }

            if (mergeCount >= 0) {
                result.kind = "merge"
                result.addedCount = mergeCount
                results.add(result)
                continue
            }

            var existingOwner: String? = null
            for (record in packs) {
                if (record.id != packId && record.soloFiles.contains(relPath)) {
                    existingOwner = record.id
                    break
                }
            }

            val existingConflict = conflictsForPkg?.get(relPath)
            val ownerId = existingConflict?.owner ?: existingOwner

            when {
                packId == ownerId -> result.kind = "already_owned"
                ownerId != null -> {
                    val ownerPriority = packs.firstOrNull { it.id == ownerId }?.priority ?: -1
                    result.kind = if (priority > ownerPriority) "conflict_win" else "conflict_lose"
                    result.opponent = ownerId
                    result.opponentPriority = ownerPriority
                }
                else -> result.kind = "solo"
            }
            results.add(result)
        }

        return results
    }

    // ==================================================================
    // INSTALL
    // ==================================================================

    fun installPack(
        index: GameIndex,
        scannedPack: Map<String, ScannedPackage>,
        packId: String,
        requestedPriority: Int
    ): InstallResult {
        val result = InstallResult()
        if (index.cryptoMeta == null) {
            result.err = "index.cryptoMeta missing"
            return result
        }

        val prism = readPrismFile()
        val priority = if (requestedPriority == NO_PRIORITY) {
            defaultPriority(prism, scannedPack).also {
                log.log("installPack", "no priority given, defaulting to $it")
            }
        } else {
            requestedPriority
        }

        val touchedPackages = mutableSetOf<String>()
        val touchedGlobalJson = mutableSetOf<String>()
        var anyFailure = false

        for ((pkgName, scanned) in scannedPack) {
            val ok = if (PrismPaths.isGlobalJsonKey(pkgName)) {
                applyGlobalJson(prism, pkgName, scanned.files, packId, priority)
            } else {
                applyPackToPackage(index, prism, pkgName, scanned.files, packId, priority)
            }
            if (ok) {
                if (PrismPaths.isGlobalJsonKey(pkgName)) touchedGlobalJson.add(pkgName) else touchedPackages.add(pkgName)
                result.perPackage[pkgName] = true
            } else {
                anyFailure = true
                result.perPackage[pkgName] = false
            }
        }

        if (anyFailure) {
            result.err = "one or more packages failed to apply"
            return result
        }
        if (touchedPackages.isEmpty() && touchedGlobalJson.isEmpty()) {
            result.err = "no packages were modified"
            return result
        }

        for (pkgName in touchedPackages) {
            val prefixedName = prism.packages[pkgName]?.prefixedName ?: pkgName
            val gamePackageDir = paths.PACKAGES + prefixedName
            val existingEntry = index.byName[prefixedName]
            val rebuilt = rebuildPackageEntry(prefixedName, gamePackageDir, existingEntry)
            if (existingEntry == null) {
                index.list.put(rebuilt)
                index.byName[prefixedName] = rebuilt
                log.log("installPack", "registered new .packages entry for $prefixedName")
            }
        }

        if (touchedPackages.isNotEmpty()) {
            if (!writeIndex(index, skipSizeCheck = false)) {
                result.err = "index write failed"
                return result
            }
            result.indexWritten = true
        }

        result.ok = true
        return result
    }

    // ==================================================================
    // UNINSTALL
    // ==================================================================

    fun uninstallPack(index: GameIndex, packId: String): InstallResult {
        val result = InstallResult()
        if (index.cryptoMeta == null) {
            result.err = "index.cryptoMeta missing"
            return result
        }

        var prism = readPrismFile()

        val targetPackages = prism.packages.entries
            .filter { entry -> entry.value.packs.any { it.id == packId } }
            .map { it.key }
            .toSet()

        val targetGlobalJson = prism.globalJson.entries
            .filter { entry -> entry.value.packs.any { it.id == packId } }
            .map { it.key }
            .toSet()

        if (targetPackages.isEmpty() && targetGlobalJson.isEmpty()) {
            result.err = "Pack '$packId' is not installed"
            return result
        }

        val prismSnapshot = prism.deepCopy()
        val dirSnapshots = LinkedHashMap<String, String>()

        for (pkgName in targetPackages) {
            val prefixedName = prism.packages[pkgName]?.prefixedName ?: continue
            val liveDir = paths.PACKAGES + prefixedName
            val backupDir = liveDir + "_uninstall_backup"
            fs.deleteRecursive(backupDir)
            fs.copyRecursive(liveDir, backupDir)
            dirSnapshots[pkgName] = backupDir
        }

        var anyFailure = false
        var failureReason: String? = null
        val touchedPackages = mutableSetOf<String>()

        for (pkgName in targetPackages) {
            if (removePackFromPackage(index, prism, pkgName, packId)) {
                touchedPackages.add(pkgName)
                result.perPackage[pkgName] = true
            } else {
                anyFailure = true
                failureReason = "removing from $pkgName"
                result.perPackage[pkgName] = false
            }
        }

        for (bucketKey in targetGlobalJson) {
            if (removeGlobalJson(prism, bucketKey, packId)) {
                result.perPackage[bucketKey] = true
            } else {
                anyFailure = true
                failureReason = "removing global JSON from $bucketKey"
                result.perPackage[bucketKey] = false
            }
        }

        fun rollback(reason: String) {
            log.log("uninstallPack", "ROLLING BACK - $reason")
            prism = prismSnapshot
            for ((pkgName, backupDir) in dirSnapshots) {
                val prefixedName = prism.packages[pkgName]?.prefixedName
                if (prefixedName != null) {
                    val liveDir = paths.PACKAGES + prefixedName
                    fs.deleteRecursive(liveDir)
                    fs.copyRecursive(backupDir, liveDir)
                }
                fs.deleteRecursive(backupDir)
            }
            writePrismFile(prism)
        }

        if (anyFailure) {
            rollback(failureReason ?: "unknown")
            result.err = "uninstall failed - mod pack restored"
            return result
        }

        if (touchedPackages.isNotEmpty()) {
            for (pkgName in touchedPackages) {
                val currentName = prism.packages[pkgName]?.prefixedName ?: pkgName
                val gamePackageDir = paths.PACKAGES + currentName
                index.byName[currentName]?.let { existing ->
                    rebuildPackageEntry(currentName, gamePackageDir, existing)
                }
            }

            if (!writeIndex(index, skipSizeCheck = true)) {
                rollback("index write failed")
                result.err = "index write failed - mod pack restored"
                return result
            }
            result.indexWritten = true
        }

        writePrismFile(prism)

        for (backupDir in dirSnapshots.values) fs.deleteRecursive(backupDir)

        result.ok = true
        return result
    }

    // ==================================================================
    // CHANGE ORDER
    // ==================================================================

    fun changeOrder(index: GameIndex, packId: String, newPriority: Int): InstallResult {
        val result = InstallResult()
        if (index.cryptoMeta == null) {
            result.err = "index.cryptoMeta missing"
            return result
        }

        var prism = readPrismFile()

        val touchedPackages = prism.packages.entries
            .filter { entry -> entry.value.packs.any { it.id == packId } }
            .map { it.key }
            .toSet()

        val touchedGlobalJson = prism.globalJson.entries
            .filter { entry -> entry.value.packs.any { it.id == packId } }
            .map { it.key }
            .toSet()

        if (touchedPackages.isEmpty() && touchedGlobalJson.isEmpty()) {
            result.err = "Pack '$packId' is not installed"
            return result
        }

        val prismSnapshot = prism.deepCopy()
        val dirSnapshots = LinkedHashMap<String, String>()
        for (pkgName in touchedPackages) {
            val prefixedName = prism.packages[pkgName]?.prefixedName ?: continue
            val liveDir = paths.PACKAGES + prefixedName
            val backupDir = liveDir + "_reorder_backup"
            fs.deleteRecursive(backupDir)
            fs.copyRecursive(liveDir, backupDir)
            dirSnapshots[pkgName] = backupDir
        }

        for (pkgName in touchedPackages) {
            prism.packages[pkgName]?.packs?.forEach { if (it.id == packId) it.priority = newPriority }
        }
        for (bucketKey in touchedGlobalJson) {
            prism.globalJson[bucketKey]?.packs?.forEach { if (it.id == packId) it.priority = newPriority }
        }

        val changedPackages = mutableSetOf<String>()
        for (pkgName in touchedPackages) {
            if (reconcilePackageConflicts(prism, pkgName, packId)) changedPackages.add(pkgName)
        }

        if (changedPackages.isNotEmpty()) {
            for (pkgName in changedPackages) {
                val currentName = prism.packages[pkgName]?.prefixedName ?: pkgName
                val gamePackageDir = paths.PACKAGES + currentName
                index.byName[currentName]?.let { existing ->
                    rebuildPackageEntry(currentName, gamePackageDir, existing)
                }
            }
            if (!writeIndex(index, skipSizeCheck = true)) {
                log.log("changeOrder", "ROLLING BACK - index write failed")
                prism = prismSnapshot
                for ((pkgName, backupDir) in dirSnapshots) {
                    val prefixedName = prism.packages[pkgName]?.prefixedName
                    if (prefixedName != null) {
                        val liveDir = paths.PACKAGES + prefixedName
                        fs.deleteRecursive(liveDir)
                        fs.copyRecursive(backupDir, liveDir)
                    }
                    fs.deleteRecursive(backupDir)
                }
                writePrismFile(prism)
                result.err = "index write failed - reorder rolled back"
                return result
            }
            result.indexWritten = true
        }

        writePrismFile(prism)
        for (backupDir in dirSnapshots.values) fs.deleteRecursive(backupDir)

        for (pkgName in touchedPackages) result.perPackage[pkgName] = changedPackages.contains(pkgName)
        result.ok = true
        return result
    }

    /** Re-resolves conflicts in one package after a priority change. */
    private fun reconcilePackageConflicts(
        prism: PrismTracker,
        originalPackageName: String,
        changedPackId: String
    ): Boolean {
        val pkgEntry = prism.packages[originalPackageName] ?: return false
        val conflictsForPkg = prism.conflicts[originalPackageName] ?: return false
        val gamePackageDir = paths.PACKAGES + pkgEntry.prefixedName
        var anyChange = false

        for (relPath in conflictsForPkg.keys.toList()) {
            val conflict = conflictsForPkg[relPath] ?: continue
            val involves = changedPackId == conflict.owner || conflict.contenders.any { it.id == changedPackId }
            if (!involves) continue

            val candidates = mutableListOf<PrismTracker.Contender>()
            conflict.owner?.let { owner ->
                val priority = priorityOf(pkgEntry.packs, owner)
                if (priority >= 0) candidates.add(PrismTracker.Contender(owner, priority, ""))
            }
            for (contender in conflict.contenders) {
                val priority = priorityOf(pkgEntry.packs, contender.id)
                if (priority >= 0) contender.priority = priority
                candidates.add(contender)
            }
            if (candidates.isEmpty()) continue

            var best = candidates.first()
            for (candidate in candidates) {
                if (candidate.priority > best.priority) best = candidate
            }
            if (best.id == conflict.owner) continue

            val destPath = "$gamePackageDir/$relPath"
            val oldOwnerId = conflict.owner
            val oldOwnerPriority = if (oldOwnerId == null) -1 else priorityOf(pkgEntry.packs, oldOwnerId)

            val oldOwnerStash = if (oldOwnerId == null) null else stashPath(oldOwnerId, originalPackageName, relPath)
            if (oldOwnerStash != null && !fs.copy(destPath, oldOwnerStash)) {
                log.log("reconcilePackageConflicts", "failed to stash outgoing owner $oldOwnerId for $relPath")
                return false
            }

            val bestContender = conflict.contenders.firstOrNull { it.id == best.id }
            if (bestContender != null) {
                if (!fs.copy(bestContender.stashPath, destPath)) {
                    log.log("reconcilePackageConflicts", "failed to promote ${best.id} for $relPath")
                    return false
                }
                fs.delete(bestContender.stashPath)
            }

            val newContenders = conflict.contenders.filter { it.id != best.id }.toMutableList()
            if (oldOwnerId != null && oldOwnerStash != null) {
                newContenders.add(PrismTracker.Contender(oldOwnerId, maxOf(0, oldOwnerPriority), oldOwnerStash))
            }
            conflict.contenders.clear()
            conflict.contenders.addAll(newContenders)
            conflict.owner = best.id
            anyChange = true

            log.log(
                "reconcilePackageConflicts",
                "$originalPackageName/$relPath owner changed $oldOwnerId -> ${best.id}"
            )
        }

        return anyChange
    }

    private fun priorityOf(packs: List<PrismTracker.PackRecord>, packId: String): Int =
        packs.firstOrNull { it.id == packId }?.priority ?: -1

    companion object {
        const val NO_PRIORITY = Int.MIN_VALUE
    }
}
