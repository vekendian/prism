package org.vekendian.prism.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.vekendian.prism.core.PackInfo
import org.vekendian.prism.ui.UiState
import org.vekendian.prism.ui.components.BusyIndicator
import org.vekendian.prism.ui.components.MonoBlock
import org.vekendian.prism.ui.components.SectionCard
import org.vekendian.prism.ui.components.StatusChip

private enum class PendingAction { INSTALL, VALIDATE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoaderScreen(
    state: UiState,
    onExit: () -> Unit,
    onOpenConsole: () -> Unit,
    onRefresh: () -> Unit,
    onInstallPath: (String) -> Unit,
    onValidatePath: (String) -> Unit,
    onInstallTree: (android.net.Uri) -> Unit,
    onValidateTree: (android.net.Uri) -> Unit,
    onInstallDocument: (android.net.Uri) -> Unit,
    onValidateDocument: (android.net.Uri) -> Unit,
    onUninstall: (String) -> Unit,
    onChangePriority: (String, Int) -> Unit,
    onClearResult: () -> Unit
) {
    var sheetAction by remember { mutableStateOf<PendingAction?>(null) }
    var pendingAction by remember { mutableStateOf<PendingAction?>(null) }
    var manualDialog by remember { mutableStateOf<PendingAction?>(null) }
    var priorityDialogFor by remember { mutableStateOf<PackInfo?>(null) }
    var uninstallTarget by remember { mutableStateOf<String?>(null) }
    val sheetState = rememberModalBottomSheetState()

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            when (pendingAction) {
                PendingAction.INSTALL -> onInstallTree(uri)
                PendingAction.VALIDATE -> onValidateTree(uri)
                null -> Unit
            }
        }
        pendingAction = null
    }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            when (pendingAction) {
                PendingAction.INSTALL -> onInstallDocument(uri)
                PendingAction.VALIDATE -> onValidateDocument(uri)
                null -> Unit
            }
        }
        pendingAction = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Mod loader", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = state.contentPath ?: "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = onOpenConsole) {
                        Icon(Icons.Rounded.Terminal, contentDescription = "Console")
                    }
                    IconButton(onClick = onExit) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 3.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { sheetAction = PendingAction.INSTALL },
                        modifier = Modifier.weight(1f).height(50.dp),
                        enabled = !state.busy
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Text("  Install")
                    }
                    FilledTonalButton(
                        onClick = { sheetAction = PendingAction.VALIDATE },
                        modifier = Modifier.weight(1f).height(50.dp),
                        enabled = !state.busy
                    ) {
                        Text("Validate")
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
        ) {
            BusyIndicator(state.busy, state.busyLabel)
            Spacer(Modifier.height(8.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusChip(text = state.mode?.label ?: "—")
                StatusChip(
                    text = "${state.packs.size} pack${if (state.packs.size == 1) "" else "s"}",
                    container = MaterialTheme.colorScheme.surfaceContainerHigh,
                    content = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (state.conflictCount > 0) {
                    StatusChip(
                        text = "${state.conflictCount} conflicts",
                        container = MaterialTheme.colorScheme.errorContainer,
                        content = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            if (state.resultText.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                SectionCard(
                    title = "Last operation",
                    trailing = {
                        TextButton(onClick = onClearResult) { Text("Dismiss") }
                    }
                ) {
                    MonoBlock(state.resultText, maxHeight = 240)
                }
            }

            Spacer(Modifier.height(16.dp))

            SectionCard(title = "Installed packs") {
                if (state.packs.isEmpty()) {
                    Text(
                        text = "No packs installed in this game directory yet. " +
                            "Use Install to add one.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        state.packs.forEach { pack ->
                            PackRow(
                                pack = pack,
                                enabled = !state.busy,
                                onChangePriority = { priorityDialogFor = pack },
                                onUninstall = { uninstallTarget = pack.id }
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            Text(
                text = "Priority decides which pack owns a contested file. Higher wins. " +
                    "Reordering re-resolves conflicts and rebuilds the affected checksums.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(28.dp))
        }
    }

    val activeAction = sheetAction
    if (activeAction != null) {
        val verb = if (activeAction == PendingAction.INSTALL) "Install" else "Validate"
        ModalBottomSheet(
            onDismissRequest = { sheetAction = null },
            sheetState = sheetState
        ) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                Text(
                    text = if (activeAction == PendingAction.INSTALL) "Install a mod pack" else "Validate a mod pack",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "A pack is a folder or .zip with manifest.json at its root.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(18.dp))

                SheetAction(
                    icon = Icons.Rounded.FolderOpen,
                    title = "Browse folder",
                    subtitle = "Pick the pack folder with the system picker"
                ) {
                    sheetAction = null
                    pendingAction = activeAction
                    folderPicker.launch(null)
                }
                SheetAction(
                    icon = Icons.Rounded.Description,
                    title = "Browse .zip",
                    subtitle = "Prism extracts it to its own cache first"
                ) {
                    sheetAction = null
                    pendingAction = activeAction
                    documentPicker.launch(arrayOf("*/*"))
                }
                SheetAction(
                    icon = Icons.Rounded.Tune,
                    title = "Enter a path",
                    subtitle = "For a folder Prism can already read"
                ) {
                    sheetAction = null
                    manualDialog = activeAction
                }
            }
        }
    }

    manualDialog?.let { action ->
        PathDialog(
            action = action,
            onDismiss = { manualDialog = null },
            onConfirm = { path ->
                manualDialog = null
                if (action == PendingAction.INSTALL) onInstallPath(path) else onValidatePath(path)
            }
        )
    }

    priorityDialogFor?.let { pack ->
        PriorityDialog(
            pack = pack,
            onDismiss = { priorityDialogFor = null },
            onConfirm = { priority ->
                priorityDialogFor = null
                onChangePriority(pack.id, priority)
            }
        )
    }

    uninstallTarget?.let { packId ->
        AlertDialog(
            onDismissRequest = { uninstallTarget = null },
            title = { Text("Uninstall $packId?") },
            text = {
                Text(
                    "Its files are removed and the game package is restored to its " +
                        "original name if no other pack uses it."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    uninstallTarget = null
                    onUninstall(packId)
                }) { Text("Uninstall") }
            },
            dismissButton = {
                TextButton(onClick = { uninstallTarget = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun PackRow(
    pack: PackInfo,
    enabled: Boolean,
    onChangePriority: () -> Unit,
    onUninstall: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = pack.id,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${pack.packageCount} package${if (pack.packageCount == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusChip(text = "priority ${pack.priority}")
                if (pack.priorityMismatch) {
                    Spacer(Modifier.size(6.dp))
                    StatusChip(
                        text = "mixed",
                        container = MaterialTheme.colorScheme.errorContainer,
                        content = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onChangePriority, enabled = enabled) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("  Priority")
                }
                TextButton(onClick = onUninstall, enabled = enabled) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("  Uninstall")
                }
            }
        }
    }
}

@Composable
private fun SheetAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null)
            Column(Modifier.padding(start = 14.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun PathDialog(
    action: PendingAction,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var path by remember { mutableStateOf("/sdcard/prism/CoolModPack") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (action == PendingAction.INSTALL) "Install from path" else "Validate from path") },
        text = {
            Column {
                Text(
                    text = "Folder containing manifest.json, or a .zip file.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    singleLine = false,
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(path) }) {
                Text(if (action == PendingAction.INSTALL) "Install" else "Validate")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun PriorityDialog(pack: PackInfo, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    var value by remember { mutableStateOf(pack.priority.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Priority for ${pack.id}") },
        text = {
            Column {
                Text(
                    text = "Higher priority wins a file conflict.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it.filter { ch -> ch.isDigit() || ch == '-' } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { value.toIntOrNull()?.let(onConfirm) ?: onDismiss() }) { Text("Set") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
