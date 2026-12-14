package org.vekendian.prism.game

import java.util.regex.Pattern

/**
 * Turns the output of the root game scan into installs.
 *
 * Kept free of Android APIs so the parser can be exercised off-device against
 * real script output.
 */
object RootScan {

    const val HCR2_PACKAGE = "com.fingersoft.hcr2"

    fun parse(output: String): GameScanResult {
        val lines = output.lines()
        val userLabels = HashMap<String, String>()
        for (line in lines) {
            if (!line.startsWith("USERS:")) continue
            val matcher = Pattern.compile("UserInfo\\{(\\d+):([^:}]+)").matcher(line)
            while (matcher.find()) {
                userLabels[matcher.group(1) ?: ""] = matcher.group(2) ?: ""
            }
        }

        val gameInstalled = lines.any {
            (it.startsWith("PKG:") || it.startsWith("PATHS:")) && it.contains(HCR2_PACKAGE)
        }
        val reportedDataDir = lines.firstOrNull { it.startsWith("DATADIR:") }
            ?.removePrefix("DATADIR:")?.trim()?.takeIf { it.isNotEmpty() }
        val listings = HashMap<String, String>()
        for (line in lines) {
            when {
                line.startsWith("LSF:") -> {
                    val parts = line.removePrefix("LSF:").split(":", limit = 2)
                    if (parts.size == 2) listings[parts[0]] = "files/: ${parts[1]}"
                }
                line.startsWith("LS:") -> {
                    val parts = line.removePrefix("LS:").split(":", limit = 2)
                    if (parts.size == 2 && listings[parts[0]] == null) {
                        listings[parts[0]] = "data/: ${parts[1]}"
                    }
                }
            }
        }

        val installs = mutableListOf<GameInstall>()
        val seen = HashSet<String>()
        for (line in lines) {
            if (!line.startsWith("INSTALL:")) continue
            val parts = line.removePrefix("INSTALL:").split(":", limit = 4)
            if (parts.size < 4) continue
            val slot = parts[0]
            val uid = parts[1].takeIf { it.isNotEmpty() }
            val indexPresent = parts[2] == "1"
            val rawContent = parts[3]
            val contentPath = rawContent.let { if (it.isEmpty()) "" else if (it.endsWith("/")) it else "$it/" }
            // /data/data/<pkg> and /data/user/0/<pkg> are the same directory.
            val identity = contentPath.replace("/data/data/", "/data/user/0/").ifEmpty { slot }
            if (!seen.add(identity)) continue
            val dataDir = rawContent
                .removeSuffix("/files/content_cache")
                .removeSuffix("/content_cache")
                .ifEmpty {
                    if (reportedDataDir != null && slot == "0") reportedDataDir
                    else "/data/user/$slot/$HCR2_PACKAGE"
                }
            installs.add(
                GameInstall(
                    userSlot = slot,
                    userLabel = userLabels[slot],
                    uid = uid,
                    dataDir = dataDir,
                    contentPath = contentPath,
                    indexPresent = indexPresent,
                    viaRoot = true,
                    note = when {
                        contentPath.isNotEmpty() -> null
                        else -> listings[slot]?.let { "no content_cache — $it" }
                            ?: "no content_cache in this data dir"
                    }
                )
            )
        }

        val report = StringBuilder()
        for (install in installs) {
            report.append("user ").append(install.userSlot).append(": ").append(install.dataDir).append('\n')
            if (install.contentPath.isEmpty()) {
                report.append("  ").append(install.note ?: "no content_cache").append('\n')
            } else {
                report.append("  ").append(install.contentPath)
                    .append(if (install.indexPresent) "" else " (no .packages yet)").append('\n')
            }
        }
        val diagnostics = lines.filter {
            it.startsWith("ID:") || it.startsWith("CTX:") || it.startsWith("DATADIR:") ||
                it.startsWith("PMDIR:") || it.startsWith("LSDATA:") || it.startsWith("LSUSER:") ||
                it.startsWith("PROBE")
        }
        if (diagnostics.isNotEmpty()) {
            report.append('\n').append("root shell: ").append('\n')
            for (line in diagnostics) report.append("  ").append(line).append('\n')
        }
        if (installs.isEmpty()) {
            report.append('\n')
            report.append(
                when {
                    !gameInstalled -> "HCR2 ($HCR2_PACKAGE) is not installed for any user."
                    reportedDataDir != null ->
                        "HCR2 is installed and reports its data dir as:\n$reportedDataDir\n\n" +
                            "That path is not reachable from the root shell. If the game is a cloned " +
                            "or dual app, open its clone, or use virtual space mode."
                    else ->
                        "HCR2 is installed but no data directory exists yet.\n\n" +
                            "Open the game once and let it finish loading, then scan again."
                }
            )
        }
        return GameScanResult(
            installs.sortedBy { it.userSlot.toIntOrNull() ?: 999 },
            report.toString().trim(),
            gameInstalled
        )
    }
}
