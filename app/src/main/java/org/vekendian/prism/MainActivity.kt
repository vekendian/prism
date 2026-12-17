package org.vekendian.prism

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.vekendian.prism.ui.PrismViewModel
import org.vekendian.prism.ui.Screen
import org.vekendian.prism.ui.screens.ConsoleScreen
import org.vekendian.prism.ui.screens.HomeScreen
import org.vekendian.prism.ui.screens.LearnScreen
import org.vekendian.prism.ui.screens.LoaderScreen
import org.vekendian.prism.ui.screens.RootSetupScreen
import org.vekendian.prism.ui.screens.VirtualSpaceScreen
import org.vekendian.prism.ui.theme.PrismTheme

class MainActivity : ComponentActivity() {

    private val viewModel: PrismViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PrismTheme {
                PrismApp(viewModel)
            }
        }
    }
}

@Composable
private fun PrismApp(viewModel: PrismViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.consumeMessage()
    }

    // Back gesture mirrors the old activity stack.
    BackHandler(enabled = state.screen != Screen.HOME) {
        when (state.screen) {
            Screen.CONSOLE -> viewModel.closeConsole()
            Screen.LOADER -> viewModel.exitLoader()
            else -> viewModel.backToHome()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { _ ->
        when (state.screen) {
            Screen.HOME -> HomeScreen(
                state = state,
                onDetect = viewModel::detectEnvironment,
                onOpen = viewModel::openLoaderFromSelection,
                onOpenRoot = viewModel::openRootSetup,
                onOpenVirtualSpace = viewModel::openVirtualSpace,
                onOpenLearn = viewModel::openLearn
            )

            Screen.ROOT_SETUP -> RootSetupScreen(
                state = state,
                onBack = viewModel::backToHome,
                onRecheck = viewModel::detectRoot,
                onSelect = viewModel::selectInstall,
                onContinue = viewModel::openLoaderFromSelection
            )

            Screen.VIRTUAL_SPACE -> VirtualSpaceScreen(
                state = state,
                onBack = viewModel::backToHome,
                onScan = viewModel::scanVirtualSpace,
                onSelect = viewModel::selectInstall,
                onManualPathChange = viewModel::updateManualPath,
                onUseManualPath = viewModel::useManualPath,
                onContinue = viewModel::openLoaderFromSelection
            )

            Screen.LOADER -> LoaderScreen(
                state = state,
                onExit = viewModel::exitLoader,
                onOpenConsole = viewModel::openConsole,
                onRefresh = viewModel::refreshPacks,
                onInstallPath = viewModel::installFromPath,
                onValidatePath = viewModel::validateFromPath,
                onInstallTree = viewModel::installFromTree,
                onValidateTree = viewModel::validateFromTree,
                onInstallDocument = viewModel::installFromDocument,
                onValidateDocument = viewModel::validateFromDocument,
                onUninstall = viewModel::uninstall,
                onChangePriority = viewModel::changePriority,
                onClearResult = viewModel::clearResult
            )

            Screen.CONSOLE -> ConsoleScreen(
                state = state,
                onBack = viewModel::closeConsole,
                onRefresh = viewModel::loadLog
            )

            Screen.LEARN -> LearnScreen(
                onBack = viewModel::backToHome
            )
        }
    }
}
