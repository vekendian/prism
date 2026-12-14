package org.vekendian.prism.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.vekendian.prism.game.GameInstall
import org.vekendian.prism.ui.UiState
import org.vekendian.prism.ui.components.Callout
import org.vekendian.prism.ui.components.InfoRow
import org.vekendian.prism.ui.components.MonoBlock
import org.vekendian.prism.ui.components.SectionCard
import org.vekendian.prism.ui.components.StatusChip

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RootSetupScreen(
    state: UiState,
    onBack: () -> Unit,
    onRecheck: () -> Unit,
    onSelect: (GameInstall) -> Unit,
    onContinue: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Root", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "su · Magisk · KernelSU · APatch",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onRecheck) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Re-check")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
        ) {
            Spacer(Modifier.height(8.dp))

            val status = state.rootStatus

            when {
                state.detectingRoot -> SectionCard(title = "Checking root") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        Text(
                            text = "Approve the su request if your manager asks.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(start = 14.dp)
                        )
                    }
                }

                status == null -> Callout("Root has not been checked yet.", error = false)

                !status.available -> Callout(
                    text = status.error ?: "su is not available.",
                    error = true
                )

                else -> SectionCard(
                    title = "Root environment",
                    trailing = {
                        StatusChip(
                            text = status.provider.label,
                            container = MaterialTheme.colorScheme.tertiaryContainer,
                            content = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                ) {
                    InfoRow("Manager", status.provider.label)
                    status.version?.let { InfoRow("Version", it) }
                    status.suPath?.let { InfoRow("su", it, mono = true) }
                    status.androidRelease?.let { InfoRow("Android", it) }
                    status.selinux?.let { InfoRow("SELinux", it) }
                    status.notes.forEach { note ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = note,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            SectionCard(title = "Hill Climb Racing 2") {
                if (state.gameInstalls.isEmpty()) {
                    Text(
                        text = "No HCR2 data directory found. Install the game, launch it once, then re-check.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        state.gameInstalls.forEach { install ->
                            InstallRow(
                                install = install,
                                selected = state.selectedInstall?.dataDir == install.dataDir,
                                onSelect = { onSelect(install) }
                            )
                        }
                    }
                }
                if (state.gameReport.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    val clipboard = LocalClipboardManager.current
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Scan report",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            clipboard.setText(AnnotatedString(state.gameReport))
                        }) {
                            Text("Copy")
                        }
                    }
                    MonoBlock(state.gameReport, maxHeight = 200)
                }
            }

            Spacer(Modifier.height(16.dp))

            Button(
                onClick = onContinue,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                enabled = state.selectedInstall?.contentPath?.isNotEmpty() == true && !state.busy
            ) {
                Icon(Icons.Rounded.Security, contentDescription = null)
                Spacer(Modifier.height(0.dp))
                Text("  Open mod loader")
            }

            Spacer(Modifier.height(12.dp))

            Text(
                text = "Prism opens one root shell for the whole session and performs every " +
                    "read and write through it. Files it creates are handed back to the game's " +
                    "uid with restorecon, so nothing stays mislabelled after you exit.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun InstallRow(install: GameInstall, selected: Boolean, onSelect: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
        )
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = onSelect)
            Column(Modifier.weight(1f)) {
                Text(
                    text = install.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (install.contentPath.isEmpty()) install.dataDir else install.contentPath,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (install.note != null) {
                    Text(
                        text = install.note,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            if (install.indexPresent) {
                StatusChip(text = "ready")
            }
        }
    }
}
