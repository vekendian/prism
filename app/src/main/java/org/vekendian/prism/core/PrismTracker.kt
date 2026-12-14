package org.vekendian.prism.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * The `packages/.prism` tracking file: which game packages Prism renamed,
 * which packs own which files, and how conflicts were resolved.
 */
class PrismTracker {

    class PackRecord(var id: String = "", var priority: Int = 0) {
        val soloFiles = mutableListOf<String>()
        val mergeFiles = mutableMapOf<String, Int>()
    }

    class Contender(var id: String = "", var priority: Int = 0, var stashPath: String = "")

    class Conflict(var owner: String? = null) {
        val contenders = mutableListOf<Contender>()
    }

    class PackageEntry(var prefixedName: String = "") {
        val packs = mutableListOf<PackRecord>()
    }

    class GlobalJsonBucket {
        val packs = mutableListOf<PackRecord>()
    }

    class InstalledPackInfo(
        var priority: Int = 0,
        var priorityMismatch: Boolean = false,
        val packages: MutableList<String> = mutableListOf()
    )

    val packages = LinkedHashMap<String, PackageEntry>()
    val conflicts = LinkedHashMap<String, LinkedHashMap<String, Conflict>>()
    val globalJson = LinkedHashMap<String, GlobalJsonBucket>()

    fun isEmpty(): Boolean = packages.isEmpty() && globalJson.isEmpty()

    /** Finds a pack's priority and the packages it contributes to. */
    fun findInstalledPack(packId: String): InstalledPackInfo? {
        var info: InstalledPackInfo? = null
        for ((origName, entry) in packages) {
            for (record in entry.packs) {
                if (record.id != packId) continue
                if (info == null) {
                    info = InstalledPackInfo(priority = record.priority)
                } else if (info.priority != record.priority) {
                    info.priorityMismatch = true
                }
                info.packages.add(origName)
            }
        }
        for ((bucketKey, bucket) in globalJson) {
            for (record in bucket.packs) {
                if (record.id != packId) continue
                if (info == null) {
                    info = InstalledPackInfo(priority = record.priority)
                } else if (info.priority != record.priority) {
                    info.priorityMismatch = true
                }
                info.packages.add(bucketKey)
            }
        }
        return info
    }

    fun toJson(): String {
        val root = JSONObject()

        val pkgsJson = JSONObject()
        for ((name, entry) in packages) {
            val packsArray = JSONArray()
            for (record in entry.packs) {
                val recordJson = JSONObject()
                recordJson.put("id", record.id)
                recordJson.put("priority", record.priority)
                recordJson.put("soloFiles", JSONArray(record.soloFiles))
                val mergeJson = JSONObject()
                for ((path, count) in record.mergeFiles) mergeJson.put(path, count)
                recordJson.put("mergeFiles", mergeJson)
                packsArray.put(recordJson)
            }
            pkgsJson.put(
                name,
                JSONObject().apply {
                    put("prefixedName", entry.prefixedName)
                    put("packs", packsArray)
                }
            )
        }
        root.put("packages", pkgsJson)

        val conflictsJson = JSONObject()
        for ((pkgName, perPath) in conflicts) {
            val pkgJson = JSONObject()
            for ((relPath, conflict) in perPath) {
                val contenders = JSONArray()
                for (contender in conflict.contenders) {
                    contenders.put(
                        JSONObject().apply {
                            put("id", contender.id)
                            put("priority", contender.priority)
                            put("stashPath", contender.stashPath)
                        }
                    )
                }
                pkgJson.put(
                    relPath,
                    JSONObject().apply {
                        conflict.owner?.let { put("owner", it) }
                        put("contenders", contenders)
                    }
                )
            }
            conflictsJson.put(pkgName, pkgJson)
        }
        root.put("conflicts", conflictsJson)

        val globalJsonOut = JSONObject()
        for ((bucketKey, bucket) in globalJson) {
            val packsArray = JSONArray()
            for (record in bucket.packs) {
                val recordJson = JSONObject()
                recordJson.put("id", record.id)
                recordJson.put("priority", record.priority)
                recordJson.put("soloFiles", JSONArray(record.soloFiles))
                val mergeJson = JSONObject()
                for ((path, count) in record.mergeFiles) mergeJson.put(path, count)
                recordJson.put("mergeFiles", mergeJson)
                packsArray.put(recordJson)
            }
            globalJsonOut.put(bucketKey, JSONObject().apply { put("packs", packsArray) })
        }
        root.put("globalJson", globalJsonOut)

        return root.toString()
    }

    /** JSON round-trip copy, used to roll back a failed uninstall or reorder. */
    fun deepCopy(): PrismTracker = fromJson(toJson())

    companion object {
        private fun keysOf(obj: JSONObject): List<String> {
            val result = mutableListOf<String>()
            val iterator = obj.keys()
            while (iterator.hasNext()) result.add(iterator.next())
            return result
        }

        private fun readPackRecord(json: JSONObject): PackRecord {
            val record = PackRecord(json.optString("id"), json.optInt("priority", 0))
            json.optJSONArray("soloFiles")?.let { array ->
                for (i in 0 until array.length()) record.soloFiles.add(array.optString(i))
            }
            json.optJSONObject("mergeFiles")?.let { merges ->
                for (key in keysOf(merges)) record.mergeFiles[key] = merges.optInt(key, 0)
            }
            return record
        }

        fun fromJson(content: String?): PrismTracker {
            val tracker = PrismTracker()
            if (content.isNullOrEmpty()) return tracker
            try {
                val root = JSONObject(content)

                root.optJSONObject("packages")?.let { pkgs ->
                    for (origName in keysOf(pkgs)) {
                        val pkgJson = pkgs.optJSONObject(origName) ?: continue
                        val entry = PackageEntry(pkgJson.optString("prefixedName"))
                        pkgJson.optJSONArray("packs")?.let { packs ->
                            for (i in 0 until packs.length()) {
                                packs.optJSONObject(i)?.let { entry.packs.add(readPackRecord(it)) }
                            }
                        }
                        tracker.packages[origName] = entry
                    }
                }

                root.optJSONObject("conflicts")?.let { conflictsJson ->
                    for (pkgName in keysOf(conflictsJson)) {
                        val perPathJson = conflictsJson.optJSONObject(pkgName) ?: continue
                        val perPath = LinkedHashMap<String, Conflict>()
                        for (relPath in keysOf(perPathJson)) {
                            val conflictJson = perPathJson.optJSONObject(relPath) ?: continue
                            val conflict = Conflict(
                                if (conflictJson.has("owner")) conflictJson.optString("owner") else null
                            )
                            conflictJson.optJSONArray("contenders")?.let { contenders ->
                                for (i in 0 until contenders.length()) {
                                    val contenderJson = contenders.optJSONObject(i) ?: continue
                                    conflict.contenders.add(
                                        Contender(
                                            contenderJson.optString("id"),
                                            contenderJson.optInt("priority", 0),
                                            contenderJson.optString("stashPath")
                                        )
                                    )
                                }
                            }
                            perPath[relPath] = conflict
                        }
                        tracker.conflicts[pkgName] = perPath
                    }
                }

                root.optJSONObject("globalJson")?.let { globalJsonJson ->
                    for (bucketKey in keysOf(globalJsonJson)) {
                        val bucketJson = globalJsonJson.optJSONObject(bucketKey) ?: continue
                        val bucket = GlobalJsonBucket()
                        bucketJson.optJSONArray("packs")?.let { packs ->
                            for (i in 0 until packs.length()) {
                                packs.optJSONObject(i)?.let { bucket.packs.add(readPackRecord(it)) }
                            }
                        }
                        tracker.globalJson[bucketKey] = bucket
                    }
                }
            } catch (e: Exception) {
                // A corrupt tracking file is treated as empty; the engine
                // rebuilds state from what it finds on disk.
                return PrismTracker()
            }
            return tracker
        }
    }
}
