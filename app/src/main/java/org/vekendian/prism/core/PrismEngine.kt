package org.vekendian.prism.core

/**
 * Entry point for the Prism engine.
 *
 * [fs] is how the engine reaches the game's data: a [LocalFs] for virtual-space
 * (or any already-accessible) paths, or a root shell filesystem in root mode.
 * [tempRoot] is an app-private directory for zip extraction.
 */
class PrismEngine(
    private val fs: PrismFs,
    contentPath: String,
    private val localFs: PrismFs = LocalFs(),
    tempRoot: String,
    logPath: String? = null
) {
    val paths = PrismPaths(contentPath)
    val log = PrismLog(fs, logPath ?: paths.LOG)

    private val loader = PrismLoader(paths, fs, localFs, log)
    private val builder = PrismBuilder(paths, fs, localFs, log)
    private val api = PrismApi(paths, fs, localFs, log, loader, builder, tempRoot)

    init {
        log.log("=== Prism engine initializing ===")
        log.log("PrismEngine", "content=$contentPath")
    }

    fun install(packPath: String): ApiResult = api.install(packPath)

    fun uninstall(packId: String): ApiResult = api.uninstall(packId)

    fun status(): ApiResult = api.status()

    fun validate(packPath: String): ApiResult = api.validate(packPath)

    fun changeOrder(packId: String, newPriority: Int): ApiResult = api.changeOrder(packId, newPriority)

    fun installedPacks(): List<PackInfo> = status().packs.map {
        PackInfo(it.id, it.priority, it.packageCount, it.priorityMismatch)
    }

    fun close() {
        log.log("=== Prism engine closed ===")
        log.flush()
        fs.commit()
        fs.close()
    }

    // ==================================================================
    // RESULT FORMATTING
    // ==================================================================

    companion object {
        fun formatStatus(result: ApiResult): String {
            if (!result.ok) return "Status error: ${result.err ?: "unknown"}"
            if (result.packs.isEmpty()) return "No Prism mod packs installed."
            val sb = StringBuilder()
            sb.append("Installed packs (${result.packs.size}), conflicts: ${result.conflictCount}\n\n")
            for (pack in result.packs) {
                sb.append("${pack.id}  [priority ${pack.priority}]\n")
                sb.append("  packages: ${pack.packages.joinToString(", ")}\n")
            }
            return sb.toString().trim()
        }

        fun formatInstall(result: ApiResult): String {
            if (!result.ok) return "Install failed:\n${result.err ?: "unknown"}"
            return "Installed ${result.packName} (${result.packId})\n\n" +
                "${result.packageCount} package(s), ${result.totalFiles} file(s)"
        }

        fun formatUninstall(result: ApiResult): String {
            if (!result.ok) return "Uninstall failed:\n${result.err ?: "unknown"}"
            return "Uninstalled."
        }

        fun formatValidate(result: ApiResult): String {
            if (!result.ok) return "Validate failed:\n${result.err ?: "unknown"}"
            val sb = StringBuilder()
            sb.append("${result.packName} (${result.packId})\n")
            sb.append("Priority previewed at: ${result.priorityUsed}\n")
            if (result.alreadyInstalled) sb.append("** ALREADY INSTALLED **\n")
            sb.append("\n${result.packageCount} package(s), ${result.totalFiles} file(s)\n")
            sb.append("  solo (no conflict): ${result.soloCount}\n")
            sb.append("  merge (JSON append): ${result.mergeCount}\n")
            sb.append("  already owned by this pack: ${result.alreadyOwnedCount}\n")
            sb.append("  would WIN a conflict: ${result.conflictWinCount}\n")
            sb.append("  would LOSE a conflict: ${result.conflictLoseCount}\n")
            sb.append("  global JSON (events/seasons/shop): ${result.globalJsonMergeCount}")
            return sb.toString()
        }

        fun formatChangeOrder(result: ApiResult): String {
            if (!result.ok) return "Change order failed:\n${result.err ?: "unknown"}"
            return "Priority updated.\n${result.changedPackageCount} package(s) changed file ownership."
        }
    }
}
