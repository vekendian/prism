package org.vekendian.prism.game

/** One Hill Climb Racing 2 install Prism can point at. */
class GameInstall(
    val userSlot: String,
    val userLabel: String?,
    val uid: String?,
    val dataDir: String,
    val contentPath: String,
    val indexPresent: Boolean,
    val viaRoot: Boolean,
    val note: String? = null
) {
    val title: String get() = if (userLabel != null) "User $userSlot · $userLabel" else "User $userSlot"
}

class GameScanResult(
    val installs: List<GameInstall>,
    val report: String,
    val gameInstalled: Boolean
)
