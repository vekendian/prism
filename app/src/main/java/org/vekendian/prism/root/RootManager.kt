package org.vekendian.prism.root

/**
 * Which root implementation is in charge. Prism only needs an interactive
 * root shell, but naming the manager lets the UI report something useful and
 * lets us explain what to do when the grant is refused.
 */
enum class RootProvider(val label: String) {
    MAGISK("Magisk"),
    KERNELSU("KernelSU"),
    KERNELSU_NEXT("KernelSU Next"),
    APATCH("APatch"),
    SUPERSU("SuperSU"),
    OTHER("Generic su"),
    NONE("No root")
}

class RootStatus(
    val available: Boolean = false,
    val provider: RootProvider = RootProvider.NONE,
    val version: String? = null,
    val suPath: String? = null,
    val androidRelease: String? = null,
    val selinux: String? = null,
    val notes: List<String> = emptyList(),
    val error: String? = null
) {
    val isEnforcing: Boolean get() = selinux?.equals("Enforcing", ignoreCase = true) == true
}

object RootManager {

    /**
     * Keeps only something that looks like a version. Some managers answer
     * `-v` with a binary path or a banner, which is not useful next to the
     * provider name in the UI.
     */
    private fun versionOf(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value.contains('/')) return null
        val first = value.lineSequence().firstOrNull()?.trim().orEmpty()
        if (first.isEmpty() || first.length > 40) return null
        return first
    }

    /**
     * Inspects the device through the already-open root shell.
     * Everything runs in one round trip.
     */
    fun inspect(shell: Shell): RootStatus {
        val result = shell.run(RootScripts.inspect())
        if (!result.success || !result.stdout.contains("UID:")) {
            return RootStatus(
                available = false,
                error = result.stderr.ifEmpty { "root shell did not answer" }
            )
        }

        val values = RootScripts.parse(result.stdout)

        val uid = values["UID"]?.toIntOrNull()
        if (uid != 0) {
            return RootStatus(available = false, error = "su did not grant uid 0 (got ${values["UID"]})")
        }

        val notes = mutableListOf<String>()
        val hasKsu = values["KSU_BIN"]?.isNotEmpty() == true || values["KSU_DIR"] == "1"
        val hasApatch = values["AP_BIN"]?.isNotEmpty() == true || values["AP_DIR"] == "1"
        val hasMagisk = values["MAGISK_BIN"]?.isNotEmpty() == true || values["MAGISK_DIR"] == "1"
        val hasSupersu = values["SS_DIR"] == "1"

        val provider: RootProvider
        val version: String?
        when {
            hasKsu -> {
                provider = RootProvider.KERNELSU
                version = versionOf(values["KSU_VER"]) ?: versionOf(values["KSU_V"])
                if (hasMagisk) notes.add("Magisk binaries are also present")
            }
            hasApatch -> {
                provider = RootProvider.APATCH
                version = versionOf(values["AP_VER"]) ?: versionOf(values["AP_V"])
                if (hasMagisk) notes.add("Magisk binaries are also present")
            }
            hasMagisk -> {
                provider = RootProvider.MAGISK
                version = versionOf(values["MAGISK_VER"])
            }
            hasSupersu -> {
                provider = RootProvider.SUPERSU
                version = null
            }
            else -> {
                provider = RootProvider.OTHER
                version = null
            }
        }

        val selinux = values["SE"]?.takeIf { it.isNotEmpty() }
        if (selinux == null) notes.add("SELinux state unknown (getenforce unavailable)")
        notes.add("Prism writes through su, so the game's ownership and SELinux labels stay untouched")

        return RootStatus(
            available = true,
            provider = provider,
            version = version,
            suPath = values["SUPATH"]?.takeIf { it.isNotEmpty() },
            androidRelease = values["REL"]?.takeIf { it.isNotEmpty() },
            selinux = selinux,
            notes = notes
        )
    }
}
