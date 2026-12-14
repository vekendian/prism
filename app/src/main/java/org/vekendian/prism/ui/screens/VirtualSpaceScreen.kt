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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.vekendian.prism.game.GameInstall
import org.vekendian.prism.ui.UiState
import org.vekendian.prism.ui.components.MonoBlock
import org.vekendian.prism.ui.components.SectionCard
import org.vekendian.prism.ui.components.StatusChip

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VirtualSpaceScreen(
    state: UiState,
    onBack: () -> Unit,
    onScan: () -> Unit,
    onSelect: (GameInstall) -> Unit,
    onManualPathChange: (String) -> Unit,
    onUseManualPath: () -> Unit,
    onContinue: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Virtual space", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Parallel space · app cloner",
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
                    IconButton(onClick = onScan) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Rescan")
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

            SectionCard(
                title = "Detected installs",
                trailing = {
                    if (state.scanningVirtual) StatusChip(text = "scanning…")
                }
            ) {
                if (state.virtualInstalls.isEmpty()) {
                    Text(
                        text = "Nothing selected yet. Scan, or type the content_cache path below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        state.virtualInstalls.forEach { install ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable { onSelect(install) },
                                shape = MaterialTheme.shapes.medium,
                                colors = CardDefaults.cardColors(
                                    containerColor = if (state.selectedInstall?.dataDir == install.dataDir) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    }
                                )
                            ) {
                                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(
                                        selected = state.selectedInstall?.dataDir == install.dataDir,
                                        onClick = { onSelect(install) }
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = install.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = install.contentPath,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        install.note?.let {
                                            Text(
                                                text = it,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                    if (install.indexPresent) StatusChip(text = "ready")
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onScan, enabled = !state.scanningVirtual) {
                        Text("Scan again")
                    }
                }
            }

            if (state.virtualReport.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                SectionCard(title = "Scan report") {
                    MonoBlock(state.virtualReport, maxHeight = 260)
                }
            }

            Spacer(Modifier.height(16.dp))

            SectionCard(title = "Manual path") {
                OutlinedTextField(
                    value = state.manualPath,
                    onValueChange = onManualPathChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("content_cache folder") },
                    placeholder = { Text("/data/data/com.fingersoft.hcr2/files/content_cache/") },
                    singleLine = false,
                    minLines = 2
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = onUseManualPath, modifier = Modifier.fillMaxWidth()) {
                    Text("Use this path")
                }
            }

            Spacer(Modifier.height(18.dp))

            Button(
                onClick = onContinue,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                enabled = state.selectedInstall?.contentPath?.isNotEmpty() == true && !state.busy
            ) {
                Text("Open mod loader")
            }

            Spacer(Modifier.height(28.dp))
        }
    }
}
