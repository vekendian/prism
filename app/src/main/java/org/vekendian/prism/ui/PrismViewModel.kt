package org.vekendian.prism.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vekendian.prism.core.ApiResult
import org.vekendian.prism.core.LocalFs
import org.vekendian.prism.core.PackInfo
import org.vekendian.prism.core.PrismEngine
import org.vekendian.prism.core.PrismFs
import org.vekendian.prism.game.GameInstall
import org.vekendian.prism.game.GameLocator
import org.vekendian.prism.root.RootFs
import org.vekendian.prism.root.RootManager
import org.vekendian.prism.root.RootStatus
import org.vekendian.prism.root.SuShell
import java.io.File

enum class Screen { HOME, ROOT_SETUP, VIRTUAL_SPACE, LOADER, CONSOLE, LEARN }

enum class LoaderMode(val label: String) {
    ROOT("Root"),
    VIRTUAL_SPACE("Virtual space"),
    MANUAL("Manual path")
}

/**
 * What Prism could work out about the device, in one place: whether root is
 * there, whether the game is installed, and which install to open.
 */
data class Environment(
    val checked: Boolean = false,
    val checking: Boolean = false,
    val rootAvailable: Boolean = false,
    val rootProvider: String? = null,
    val gameInstalled: Boolean = false,
    val install: GameInstall? = null,
    val mode: LoaderMode? = null,
    val headline: String = "",
    val detail: String = "",
    val report: String = "",
    val ready: Boolean = false
)

data class UiState(
    val screen: Screen = Screen.HOME,
    val rootStatus: RootStatus? = null,
    val detectingRoot: Boolean = false,
    val gameInstalls: List<GameInstall> = emptyList(),
    val gameReport: String = "",
    val selectedInstall: GameInstall? = null,
    val virtualInstalls: List<GameInstall> = emptyList(),
    val virtualReport: String = "",
    val scanningVirtual: Boolean = false,
    val manualPath: String = "",
    val mode: LoaderMode? = null,
    val contentPath: String? = null,
    val packs: List<PackInfo> = emptyList(),
    val conflictCount: Int = 0,
    val resultText: String = "",
    val logText: String = "",
    val busy: Boolean = false,
    val busyLabel: String? = null,
    val message: String? = null,
    val engineReady: Boolean = false,
    val environment: Environment = Environment()
)

class PrismViewModel(application: Application) : AndroidViewModel(application) {

    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    private var shell: SuShell? = null
    private var engine: PrismEngine? = null

    // ==================================================================
    // ENVIRONMENT
    // ==================================================================

    fun backToHome() {
        _state.update { it.copy(screen = Screen.HOME) }
    }

    fun openLearn() {
        _state.update { it.copy(screen = Screen.LEARN) }
    }

    /** Root only; used by the root setup screen's re-check. */
    fun detectRoot() = detectEnvironment()

    /**
     * Works out how Prism can reach the game: root first, then a virtual
     * space. Fills the home screen's single status and the setup screens'
     * lists from the same pass.
     */
    fun detectEnvironment() {
        if (_state.value.environment.checking) return
        _state.update { it.copy(environment = it.environment.copy(checking = true), message = null) }

        viewModelScope.launch {
            val detection = withContext(Dispatchers.IO) { runDetection() }
            val chosen = detection.environment.install
            _state.update {
                it.copy(
                    rootStatus = detection.rootStatus,
                    gameInstalls = detection.rootInstalls,
                    gameReport = detection.rootReport,
                    virtualInstalls = detection.virtualInstalls,
                    virtualReport = detection.virtualReport,
                    selectedInstall = chosen ?: it.selectedInstall,
                    environment = detection.environment
                )
            }
        }
    }

    private class Detection(
        val rootStatus: RootStatus?,
        val environment: Environment,
        val rootInstalls: List<GameInstall> = emptyList(),
        val rootReport: String = "",
        val virtualInstalls: List<GameInstall> = emptyList(),
        val virtualReport: String = ""
    )

    /**
     * The root shell is a live process: the manager can reap it, and a script
     * that calls `exit` would end it. Rather than treat that as "no root",
     * reopen it and try again.
     */
    private fun ensureShell(): SuShell? {
        val current = shell
        if (current != null && current.isUsable) return current
        if (current != null) {
            try {
                current.close()
            } catch (e: Exception) {
                // already gone
            }
            shell = null
        }
        val fresh = SuShell.open()
        shell = fresh
        return fresh
    }

    private fun runDetection(): Detection {
        val app = getApplication<Application>()
        var rootShell = ensureShell()

        if (rootShell == null) {
            val scan = GameLocator.scanVirtualSpace(app, null)
            val install = bestInstall(scan.installs)
            return Detection(
                rootStatus = RootStatus(
                    available = false,
                    error = "su was not found or the request was denied"
                ),
                environment = Environment(
                    checked = true,
                    checking = false,
                    rootAvailable = false,
                    gameInstalled = scan.gameInstalled,
                    install = install,
                    mode = install?.let { LoaderMode.VIRTUAL_SPACE },
                    headline = when {
                        install != null -> "Ready"
                        scan.gameInstalled -> "Root needed"
                        else -> "Game not found"
                    },
                    detail = when {
                        install != null -> "Reading the game from inside this container"
                        scan.gameInstalled ->
                            "HCR2 is installed, but Android keeps its files private. " +
                                "Use root, or run Prism inside a virtual space with the game."
                        else -> "Install Hill Climb Racing 2, open it once, then scan again"
                    },
                    report = scan.report,
                    ready = install?.contentPath?.isNotEmpty() == true
                ),
                virtualInstalls = scan.installs,
                virtualReport = scan.report
            )
        }

        var status = RootManager.inspect(rootShell)
        if (!status.available && !rootShell.isUsable) {
            rootShell = ensureShell()
            status = rootShell?.let { RootManager.inspect(it) } ?: status
        }
        if (rootShell == null || !status.available) {
            val scan = GameLocator.scanVirtualSpace(app, rootShell)
            val install = bestInstall(scan.installs)
            return Detection(
                rootStatus = status,
                environment = Environment(
                    checked = true,
                    checking = false,
                    rootAvailable = false,
                    gameInstalled = scan.gameInstalled,
                    install = install,
                    mode = install?.let { LoaderMode.VIRTUAL_SPACE },
                    headline = if (install != null) "Ready" else "Root needed",
                    detail = if (install != null) {
                        "Reading the game from inside this container"
                    } else {
                        status.error ?: "No root access"
                    },
                    report = scan.report,
                    ready = install?.contentPath?.isNotEmpty() == true
                ),
                virtualInstalls = scan.installs,
                virtualReport = scan.report
            )
        }

        var scan = GameLocator.scanWithRoot(rootShell)
        if (scan.installs.isEmpty() && !rootShell.isUsable) {
            rootShell = ensureShell()
            if (rootShell != null) {
                status = RootManager.inspect(rootShell)
                scan = GameLocator.scanWithRoot(rootShell)
            }
        }
        val install = bestInstall(scan.installs)
        val provider = status.provider.label + (status.version?.let { " $it" } ?: "")
        return Detection(
            rootStatus = status,
            environment = Environment(
                checked = true,
                checking = false,
                rootAvailable = true,
                rootProvider = provider,
                gameInstalled = scan.gameInstalled,
                install = install,
                mode = if (install != null) LoaderMode.ROOT else null,
                headline = when {
                    install?.contentPath?.isNotEmpty() == true -> "Ready"
                    install != null -> "Almost ready"
                    scan.gameInstalled -> "Game data not found"
                    else -> "Game not installed"
                },
                detail = when {
                    install?.contentPath?.isNotEmpty() == true && install.indexPresent ->
                        "User ${install.userSlot} · $provider"
                    install?.contentPath?.isNotEmpty() == true ->
                        "User ${install.userSlot} · content_cache has no .packages yet, open the game once"
                    install != null -> install.note ?: "content_cache is missing"
                    scan.gameInstalled ->
                        "HCR2 is installed, but the root shell could not see its data directory. " +
                            "Open the game, let it load, then scan again. The scan report in Root " +
                            "setup shows exactly what the shell can see."
                    else -> "Install Hill Climb Racing 2, open it once, then scan again"
                },
                report = scan.report,
                ready = install?.contentPath?.isNotEmpty() == true
            ),
            rootInstalls = scan.installs,
            rootReport = scan.report
        )
    }

    /** Prefers an install whose content_cache and index are both present. */
    private fun bestInstall(installs: List<GameInstall>): GameInstall? =
        installs.firstOrNull { it.contentPath.isNotEmpty() && it.indexPresent }
            ?: installs.firstOrNull { it.contentPath.isNotEmpty() }
            ?: installs.firstOrNull()

    fun openRootSetup() {
        _state.update { it.copy(screen = Screen.ROOT_SETUP) }
        if (_state.value.rootStatus == null) detectRoot()
    }

    fun openVirtualSpace() {
        _state.update { it.copy(screen = Screen.VIRTUAL_SPACE) }
        if (_state.value.virtualReport.isEmpty()) scanVirtualSpace()
    }

    fun scanVirtualSpace() {
        if (_state.value.scanningVirtual) return
        _state.update { it.copy(scanningVirtual = true) }

        viewModelScope.launch {
            val (installs, report) = withContext(Dispatchers.IO) {
                val result = GameLocator.scanVirtualSpace(getApplication(), ensureShell())
                result.installs to result.report
            }
            _state.update {
                it.copy(
                    scanningVirtual = false,
                    virtualInstalls = installs,
                    virtualReport = report,
                    selectedInstall = installs.firstOrNull() ?: it.selectedInstall
                )
            }
        }
    }

    fun selectInstall(install: GameInstall) {
        _state.update { it.copy(selectedInstall = install) }
    }

    fun updateManualPath(path: String) {
        _state.update { it.copy(manualPath = path) }
    }

    fun useManualPath() {
        val raw = _state.value.manualPath.trim()
        if (raw.isEmpty()) {
            _state.update { it.copy(message = "Enter a path first") }
            return
        }
        val path = if (raw.endsWith("/")) raw else "$raw/"
        val dir = File(path)
        if (!dir.isDirectory) {
            _state.update { it.copy(message = "Directory does not exist: $path") }
            return
        }
        openLoader(path, LoaderMode.MANUAL)
    }

    fun openLoaderFromSelection() {
        val install = _state.value.selectedInstall
        if (install == null) {
            _state.update { it.copy(message = "Pick an HCR2 install first") }
            return
        }
        if (install.contentPath.isEmpty()) {
            _state.update { it.copy(message = "Launch HCR2 once so content_cache exists") }
            return
        }
        openLoader(install.contentPath, if (install.viaRoot) LoaderMode.ROOT else LoaderMode.VIRTUAL_SPACE)
    }

    // ==================================================================
    // LOADER LIFECYCLE
    // ==================================================================

    private fun openLoader(contentPath: String, mode: LoaderMode) {
        _state.update { it.copy(busy = true, busyLabel = "Starting engine...", screen = Screen.LOADER, mode = mode) }

        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    engine?.close()
                    engine = null

                    val app = getApplication<Application>()
                    val fs: PrismFs = if (mode == LoaderMode.ROOT) {
                        val rootShell = ensureShell()
                            ?: return@withContext "Root shell is not available"
                        val install = _state.value.selectedInstall
                        val owner = install?.uid?.let { "$it:$it" }
                            ?: RootFs.ownershipOf(rootShell, install?.dataDir ?: contentPath)
                        RootFs(
                            initialShell = rootShell,
                            stagingDir = File(app.cacheDir, "rootstage").absolutePath,
                            ownerId = owner,
                            managedRoots = listOf("${contentPath}packages/", "${contentPath}json/"),
                            reopenShell = { ensureShell() }
                        )
                    } else {
                        LocalFs()
                    }

                    engine = PrismEngine(
                        fs = fs,
                        contentPath = contentPath,
                        localFs = LocalFs(),
                        tempRoot = app.cacheDir.absolutePath
                    )
                    null
                } catch (e: Exception) {
                    e.message ?: "Could not start the engine"
                }
            }

            if (error != null) {
                _state.update {
                    it.copy(busy = false, busyLabel = null, message = error, screen = Screen.HOME)
                }
                return@launch
            }

            _state.update { it.copy(contentPath = contentPath, engineReady = true, busy = false, busyLabel = null) }
            refreshPacks()
        }
    }

    fun exitLoader() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                engine?.close()
                engine = null
            }
            _state.update {
                it.copy(
                    screen = Screen.HOME,
                    engineReady = false,
                    packs = emptyList(),
                    resultText = "",
                    logText = "",
                    contentPath = null,
                    mode = null,
                    busy = false,
                    busyLabel = null
                )
            }
        }
    }

    fun closeConsole() {
        _state.update { it.copy(screen = Screen.LOADER) }
    }

    fun openConsole() {
        _state.update { it.copy(screen = Screen.CONSOLE) }
        loadLog()
    }

    // ==================================================================
    // OPERATIONS
    // ==================================================================

    private fun runOperation(label: String, block: (PrismEngine) -> String) {
        val current = engine
        if (current == null) {
            _state.update { it.copy(message = "Engine not ready") }
            return
        }
        _state.update { it.copy(busy = true, busyLabel = label) }

        viewModelScope.launch {
            val (text, error) = withContext(Dispatchers.IO) {
                try {
                    block(current) to null
                } catch (e: Exception) {
                    "" to (e.message ?: "operation failed")
                }
            }
            _state.update { it.copy(busy = false, busyLabel = null, resultText = text, message = error) }
            refreshPacks()
        }
    }

    fun installFromPath(path: String) {
        if (path.isBlank()) return
        runOperation("Installing...") { PrismEngine.formatInstall(it.install(path.trim())) }
    }

    fun validateFromPath(path: String) {
        if (path.isBlank()) return
        runOperation("Validating...") { PrismEngine.formatValidate(it.validate(path.trim())) }
    }

    fun installFromTree(uri: Uri) {
        val app = getApplication<Application>()
        runOperation("Importing folder...") { current ->
            val local = Saf.copyTreeToLocal(app, uri, "prism_import_${System.currentTimeMillis()}")
                ?: return@runOperation "Could not import that folder."
            try {
                PrismEngine.formatInstall(current.install(local))
            } finally {
                File(local).deleteRecursively()
            }
        }
    }

    fun validateFromTree(uri: Uri) {
        val app = getApplication<Application>()
        runOperation("Importing folder...") { current ->
            val local = Saf.copyTreeToLocal(app, uri, "prism_import_${System.currentTimeMillis()}")
                ?: return@runOperation "Could not import that folder."
            try {
                PrismEngine.formatValidate(current.validate(local))
            } finally {
                File(local).deleteRecursively()
            }
        }
    }

    fun installFromDocument(uri: Uri) {
        val app = getApplication<Application>()
        runOperation("Importing zip...") { current ->
            val file = Saf.copyDocumentToLocal(app, uri)
                ?: return@runOperation "Could not import that file."
            try {
                PrismEngine.formatInstall(current.install(file.absolutePath))
            } finally {
                file.delete()
            }
        }
    }

    fun validateFromDocument(uri: Uri) {
        val app = getApplication<Application>()
        runOperation("Importing zip...") { current ->
            val file = Saf.copyDocumentToLocal(app, uri)
                ?: return@runOperation "Could not import that file."
            try {
                PrismEngine.formatValidate(current.validate(file.absolutePath))
            } finally {
                file.delete()
            }
        }
    }

    fun uninstall(packId: String) {
        runOperation("Uninstalling $packId...") { PrismEngine.formatUninstall(it.uninstall(packId)) }
    }

    fun changePriority(packId: String, priority: Int) {
        runOperation("Updating priority...") { PrismEngine.formatChangeOrder(it.changeOrder(packId, priority)) }
    }

    fun refreshPacks() {
        val current = engine ?: return
        viewModelScope.launch {
            val (packs, conflicts) = withContext(Dispatchers.IO) {
                val status = current.status()
                status.packs.map { PackInfo(it.id, it.priority, it.packageCount, it.priorityMismatch) } to
                    status.conflictCount
            }
            _state.update { it.copy(packs = packs, conflictCount = conflicts) }
        }
    }

    fun loadLog() {
        val current = engine
        if (current == null) {
            _state.update { it.copy(logText = "Engine not ready.") }
            return
        }
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) { current.log.readLog() }
            _state.update { it.copy(logText = text) }
        }
    }

    fun clearResult() {
        _state.update { it.copy(resultText = "") }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    override fun onCleared() {
        try {
            engine?.close()
        } catch (e: Exception) {
            // ignore
        }
        engine = null
        shell?.close()
        shell = null
        super.onCleared()
    }
}
