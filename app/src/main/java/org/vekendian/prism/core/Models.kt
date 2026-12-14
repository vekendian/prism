package org.vekendian.prism.core

/** One file from a scanned mod pack. */
class ScannedFile(
    /** Full path to the source file, readable by the app process. */
    val absolutePath: String,
    /** Path relative to the package/base directory, using forward slashes. */
    val relativePath: String
)

/** The files a single mod pack contributes to one game package. */
class ScannedPackage {
    val files = mutableListOf<ScannedFile>()
}

/** A game package id plus everything Prism changed inside it. */
class GameIndex(
    var list: org.json.JSONArray,
    var raw: org.json.JSONObject,
    var cryptoMeta: Crypto.Meta?,
    var lastAssetUpdated: Long = 0,
    var listUpdated: Long = 0,
    var originalSize: Int = 0
) {
    val byName = LinkedHashMap<String, org.json.JSONObject>()

    fun buildByNameMap() {
        byName.clear()
        for (i in 0 until list.length()) {
            val entry = list.optJSONObject(i) ?: continue
            if (entry.has("name")) byName[entry.optString("name")] = entry
        }
    }

    /** relativePath -> package name, used to auto-resolve flat pack layouts. */
    fun buildPathToPackageMap(): Map<String, String> {
        val map = HashMap<String, String>()
        for (i in 0 until list.length()) {
            val entry = list.optJSONObject(i) ?: continue
            // Prism rewrites package names in the index, so map back to the
            // original name: that is the key the tracker and stash use.
            val pkgName = PrismPaths.originalName(entry.optString("name") ?: continue)
            val filelist = entry.optJSONArray("filelist") ?: continue
            for (j in 0 until filelist.length()) {
                val relPath = filelist.optString(j) ?: continue
                if (!map.containsKey(relPath)) map[relPath] = pkgName
            }
        }
        return map
    }
}

/** Outcome of one API call. Mirrors the original ApiResult surface. */
class ApiResult(
    var ok: Boolean = false,
    var err: String? = null,
    var packId: String? = null,
    var packName: String? = null,
    var packageCount: Int = 0,
    var totalFiles: Int = 0,
    var alreadyInstalled: Boolean = false,
    var priorityUsed: Int = 0,
    var mergeCount: Int = 0,
    var soloCount: Int = 0,
    var alreadyOwnedCount: Int = 0,
    var conflictWinCount: Int = 0,
    var conflictLoseCount: Int = 0,
    var globalJsonMergeCount: Int = 0,
    var packs: List<StatusPack> = emptyList(),
    var conflictCount: Int = 0,
    var changedPackageCount: Int = 0,
    var indexWritten: Boolean = false,
    var perPackage: Map<String, Boolean> = emptyMap()
)

class StatusPack(
    var id: String = "",
    var priority: Int = 0,
    val packages: MutableList<String> = mutableListOf(),
    var priorityMismatch: Boolean = false,
    var packageCount: Int = 0
)

/** A pack installed in this game directory, as shown in the UI. */
class PackInfo(
    val id: String,
    val priority: Int,
    val packageCount: Int,
    val priorityMismatch: Boolean
)
