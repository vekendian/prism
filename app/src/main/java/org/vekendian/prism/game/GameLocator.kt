package org.vekendian.prism.game

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import org.vekendian.prism.core.LocalFs
import org.vekendian.prism.root.RootScripts
import org.vekendian.prism.root.Shell
import org.vekendian.prism.root.SuShell
import java.io.File
import java.util.regex.Pattern

object GameLocator {

    const val HCR2_PACKAGE = "com.fingersoft.hcr2"

    // ==================================================================
    // ROOT
    // ==================================================================

    /**
     * Finds every user slot that has HCR2, with its uid and content path.
     * One shell round trip regardless of how many users exist.
     */
    fun scanWithRoot(shell: Shell): GameScanResult {
        val result = shell.run(RootScripts.gameScan(HCR2_PACKAGE))
        if (!result.success) {
            return GameScanResult(
                emptyList(),
                "Root scan failed: ${result.stderr.ifEmpty { "no answer from su" }}",
                gameInstalled = false
            )
        }
        return RootScan.parse(result.stdout)
    }

    // ==================================================================
    // VIRTUAL SPACE / NO ROOT
    // ==================================================================

    /**
     * Looks for HCR2 inside a virtual-space (parallel space / app cloner)
     * container, where guest apps live under the host's own data dir.
     *
     * Tries, in order: swapping our own package name for HCR2's in our
     * filesDir; walking `/data/user/<slot>/` inside the discovered host
     * container; listing sibling app dirs; and finally the common paths.
     */
    fun scanVirtualSpace(context: Context, shell: SuShell?): GameScanResult {
        val localFs = LocalFs()
        val report = StringBuilder()
        val installs = mutableListOf<GameInstall>()

        val filesDir = context.filesDir.absolutePath
        val ownPkg = context.packageName

        // A: sibling of our own data dir
        val guess = filesDir.replace(ownPkg, HCR2_PACKAGE)
        for (candidate in listOf("$guess/content_cache/", "$guess/files/content_cache/")) {
            if (localFs.isDirectory(candidate)) {
                report.append("Found HCR2 next to this app:\n$candidate\n\n")
                installs.add(
                    GameInstall(
                        userSlot = "0",
                        userLabel = null,
                        uid = null,
                        dataDir = guess,
                        contentPath = candidate,
                        indexPresent = localFs.exists("${candidate}packages/.packages"),
                        viaRoot = false
                    )
                )
                return GameScanResult(installs, report.toString().trim(), true)
            }
        }

        // B: inside the virtual space host container
        val hostPkg = findVmHostPackage(context)
        if (hostPkg != null) {
            report.append("Virtual space host: $hostPkg\n")
            val usersRoots = mutableListOf("$VM_DATA_ROOT$hostPkg/rootfs/data/user/")
            findUsersRoot(filesDir)?.let { if (it !in usersRoots) usersRoots.add(it) }

            for (usersRoot in usersRoots) {
                report.append("Scanning $usersRoot\n")
                val found = scanUserSlots(usersRoot, localFs)
                if (found.isNotEmpty()) {
                    report.append("\n")
                    return GameScanResult(found, report.toString().trim(), true)
                }
            }
        }

        // C: sibling app dirs in the same container
        val pos = filesDir.lastIndexOf(ownPkg)
        if (pos > 0) {
            val root = filesDir.substring(0, pos)
            val rootDir = File(root)
            val entries = rootDir.listFiles()
            if (entries != null) {
                report.append("Virtual space root: $root\n")
                for (dir in entries) {
                    if (!dir.isDirectory) continue
                    val pkg = dir.name
                    if (pkg == HCR2_PACKAGE) {
                        for (candidate in listOf(
                            "${dir.absolutePath}/files/content_cache/",
                            "${dir.absolutePath}/content_cache/"
                        )) {
                            if (localFs.isDirectory(candidate)) {
                                installs.add(
                                    GameInstall(
                                        userSlot = "0",
                                        userLabel = null,
                                        uid = null,
                                        dataDir = dir.absolutePath,
                                        contentPath = candidate,
                                        indexPresent = localFs.exists("${candidate}packages/.packages"),
                                        viaRoot = false
                                    )
                                )
                                report.append("HCR2 found at $candidate\n")
                                return GameScanResult(installs, report.toString().trim(), true)
                            }
                        }
                    }
                }
            }
        }

        // D: common layouts (only readable when the app already has access)
        for (root in listOf("/data/data/$HCR2_PACKAGE", "/data/user/0/$HCR2_PACKAGE")) {
            for (suffix in listOf("/files/content_cache/", "/content_cache/")) {
                val path = root + suffix
                if (localFs.isDirectory(path)) {
                    report.append("Found at $path\n")
                    installs.add(
                        GameInstall(
                            userSlot = "0",
                            userLabel = null,
                            uid = null,
                            dataDir = root,
                            contentPath = path,
                            indexPresent = localFs.exists("${path}packages/.packages"),
                            viaRoot = false
                        )
                    )
                    return GameScanResult(installs, report.toString().trim(), true)
                }
            }
        }

        val installed = isGameInstalled(context)
        report.append(
            if (installed) {
                "HCR2 is installed on this device, but Android does not let one app read another " +
                    "app's private data.\n\n" +
                    "Two ways in:\n" +
                    "• Root — Prism reads and writes the game's files through su.\n" +
                    "• Virtual space — run Prism inside the same parallel space or app cloner as " +
                    "HCR2, so both apps share one container.\n\n" +
                    "If the game is a dual-app clone, run Prism from inside that clone."
            } else {
                "HCR2 ($HCR2_PACKAGE) is not installed where Prism can see it.\n\n" +
                    "Install it, open it once so it creates its data, then scan again. Inside a " +
                    "virtual space, install it in the same container as Prism."
            }
        )
        return GameScanResult(emptyList(), report.toString().trim(), installed)
    }

    /** True when the game is installed as far as this app can tell. */
    fun isGameInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(HCR2_PACKAGE, 0)
        true
    } catch (e: Exception) {
        false
    }

    private const val VM_DATA_ROOT = "/data/data/"
    private const val MAX_SCAN_DEPTH = 8

    /**
     * ApplicationInfo.dataDir is the reliable leak: virtual space hosts often
     * spoof Context but not PackageManager, exposing paths like
     * /data/data/com.host/rootfs/data/user/0/guest.
     */
    private fun findVmHostPackage(context: Context): String? {
        val ownPkg = context.packageName
        val pm = context.packageManager

        try {
            val selfInfo = pm.getApplicationInfo(ownPkg, 0)
            extractVmHostFromRootfsPath(selfInfo.dataDir)?.let { return it }
        } catch (e: Exception) {
            // ignore
        }

        try {
            for (info: ApplicationInfo in pm.getInstalledApplications(0)) {
                if (info.packageName == ownPkg) continue
                extractVmHostFromRootfsPath(info.dataDir)?.let { return it }
            }
        } catch (e: Exception) {
            // ignore
        }

        val guess = extractFirstPackageSegment(context.filesDir.absolutePath)
        return if (guess != null && guess != ownPkg) guess else null
    }

    private fun extractVmHostFromRootfsPath(dataDir: String?): String? {
        if (dataDir == null) return null
        val matcher = Pattern.compile("^/data/data/([^/]+)/rootfs/").matcher(dataDir)
        return if (matcher.find()) matcher.group(1) else null
    }

    private fun extractFirstPackageSegment(path: String): String? {
        Pattern.compile("^/data/data/([^/]+)").matcher(path).let {
            if (it.find()) return it.group(1)
        }
        Pattern.compile("^/data/user/\\d+/([^/]+)").matcher(path).let {
            if (it.find()) return it.group(1)
        }
        return null
    }

    private fun findUsersRoot(filesDir: String): String? {
        val idx = filesDir.indexOf("/data/user/")
        if (idx < 0) return null
        return filesDir.substring(0, idx) + "/data/user/"
    }

    private fun scanUserSlots(usersRoot: String, localFs: LocalFs): List<GameInstall> {
        val usersDir = File(usersRoot)
        val slots = usersDir.listFiles()?.filter { it.isDirectory && it.name.toIntOrNull() != null }
            ?.sortedBy { it.name.toInt() } ?: return emptyList()

        val installs = mutableListOf<GameInstall>()
        for (slot in slots) {
            val direct = File(slot, HCR2_PACKAGE)
            val match = if (direct.isDirectory) direct else findShortestMatch(slot, HCR2_PACKAGE, MAX_SCAN_DEPTH)
            if (match == null) continue

            val base = match.absolutePath
            var content: String? = null
            for (candidate in listOf("$base/files/content_cache/", "$base/content_cache/")) {
                if (localFs.isDirectory(candidate)) {
                    content = candidate
                    break
                }
            }
            installs.add(
                GameInstall(
                    userSlot = slot.name,
                    userLabel = null,
                    uid = null,
                    dataDir = base,
                    contentPath = content ?: "$base/files/content_cache/",
                    indexPresent = content != null && localFs.exists("${content}packages/.packages"),
                    viaRoot = false,
                    note = if (content == null) "content_cache missing — launch HCR2 once in this slot" else null
                )
            )
        }
        return installs
    }

    private fun findShortestMatch(root: File, targetName: String, maxDepth: Int): File? {
        var best: File? = null
        var currentLevel = listOf(root)
        var depth = 0
        while (currentLevel.isNotEmpty() && depth < maxDepth) {
            val nextLevel = mutableListOf<File>()
            for (dir in currentLevel) {
                val children = dir.listFiles() ?: continue
                for (child in children) {
                    if (!child.isDirectory) continue
                    if (child.name == "user_de") continue
                    if (child.name == targetName) {
                        if (best == null || child.absolutePath.length < best.absolutePath.length) best = child
                        continue
                    }
                    nextLevel.add(child)
                }
            }
            currentLevel = nextLevel
            depth++
        }
        return best
    }
}
