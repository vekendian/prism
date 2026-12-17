package org.vekendian.prism.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.vekendian.prism.BuildConfig
import org.vekendian.prism.R
import org.vekendian.prism.ui.Environment
import org.vekendian.prism.ui.LoaderMode
import org.vekendian.prism.ui.UiState
import org.vekendian.prism.ui.components.IconBadge
import org.vekendian.prism.ui.components.StatusChip

@Composable
fun HomeScreen(
    state: UiState,
    onDetect: () -> Unit,
    onOpen: () -> Unit,
    onOpenRoot: () -> Unit,
    onOpenVirtualSpace: () -> Unit,
    onOpenLearn: () -> Unit
) {
    val env = state.environment
    var showHelp by remember { mutableStateOf(false) }

    // Detect once when the screen first appears, so the user never has to
    // guess whether Prism can see the game.
    LaunchedEffect(Unit) {
        if (!env.checked) onDetect()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(24.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = painterResource(R.drawable.logo),
                contentDescription = null,
                modifier = Modifier.size(44.dp)
            )
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    text = "Prism",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Mod packs for Hill Climb Racing 2",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onDetect, enabled = !env.checking) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Scan again")
            }
        }

        Spacer(Modifier.height(20.dp))

        GameCard(
            state = state,
            onDetect = onDetect,
            onOpen = onOpen,
            onOpenRoot = onOpenRoot
        )

        Spacer(Modifier.height(26.dp))

        Text(
            text = "Access mode",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 10.dp)
        )

        ModeRow(
            icon = Icons.Rounded.Security,
            title = "Root",
            status = rootStatus(env),
            statusOk = env.rootAvailable,
            description = "Prism does its work through su, so the game keeps its own files, " +
                "owner and label. Works with Magisk, KernelSU, APatch and SuperSU.",
            onClick = onOpenRoot
        )

        Spacer(Modifier.height(10.dp))

        ModeRow(
            icon = Icons.Rounded.Layers,
            title = "Virtual space",
            status = virtualStatus(state, env),
            statusOk = state.virtualInstalls.isNotEmpty(),
            description = "No root. For parallel spaces and app cloners, where Prism and the " +
                "game share one container.",
            onClick = onOpenVirtualSpace
        )

        Spacer(Modifier.height(26.dp))

        Text(
            text = "Learn",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 10.dp)
        )

        Surface(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenLearn),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.secondaryContainer
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.School,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(24.dp)
                )
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(
                        text = "Learn Prism",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Guided tutorial: how HCR2 resolves assets, how a pack is " +
                            "built, and how Prism installs it safely.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(start = 10.dp)
                )
            }
        }

        Spacer(Modifier.height(22.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Prism edits the game's own package index. Nothing leaves your phone.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { showHelp = true }) { Text("How it works") }
        }

        Spacer(Modifier.height(24.dp))
    }

    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text("How Prism works") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HelpLine("A pack is a folder or .zip with manifest.json and a package/ folder.")
                    HelpLine("Prism matches each file against the game's own .packages index and " +
                        "adds it to the package that already owns that path.")
                    HelpLine("That package is renamed with a prism_ prefix, and its checksum is rebuilt.")
                    HelpLine("Uninstalling puts the original package back exactly as it was.")
                    HelpLine("With several packs, priority decides who wins a shared file.")
                }
            },
            confirmButton = { TextButton(onClick = { showHelp = false }) { Text("Close") } }
        )
    }
}

@Composable
private fun GameCard(
    state: UiState,
    onDetect: () -> Unit,
    onOpen: () -> Unit,
    onOpenRoot: () -> Unit
) {
    val env = state.environment

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Hill Climb Racing 2",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "com.fingersoft.hcr2",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                    )
                }
                when {
                    env.checking -> CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                    else -> StatusChip(
                        text = env.headline.ifEmpty { "Not checked" },
                        container = if (env.ready) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        content = if (env.ready) {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            Text(
                text = if (env.checking) "Checking root and looking for the game…" else env.detail,
                style = MaterialTheme.typography.bodyMedium
            )

            if (!env.checking && env.install?.contentPath?.isNotEmpty() == true) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = env.install.contentPath,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.height(16.dp))

            if (env.ready) {
                Button(
                    onClick = onOpen,
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("  Open mod loader")
                }
                if (env.mode == LoaderMode.ROOT && state.gameInstalls.size > 1) {
                    TextButton(onClick = onOpenRoot, modifier = Modifier.fillMaxWidth()) {
                        Text("${state.gameInstalls.size} users have the game · choose")
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onDetect,
                        modifier = Modifier.weight(1f),
                        enabled = !env.checking
                    ) {
                        Text("Scan again")
                    }
                    if (!env.rootAvailable) {
                        Button(onClick = onOpenRoot, modifier = Modifier.weight(1f)) {
                            Text("Set up root")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    status: String,
    statusOk: Boolean,
    description: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            IconBadge(icon)
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.size(8.dp))
                    StatusChip(
                        text = status,
                        container = if (statusOk) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        content = if (statusOk) {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp, top = 4.dp)
            )
        }
    }
}

@Composable
private fun HelpLine(text: String) {
    Row {
        Box(
            modifier = Modifier
                .padding(top = 7.dp, end = 8.dp)
                .size(5.dp)
                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50))
        )
        Text(text = text, style = MaterialTheme.typography.bodySmall)
    }
}

private fun rootStatus(env: Environment): String = when {
    env.checking -> "Checking…"
    !env.checked -> "Not checked"
    env.rootAvailable -> env.rootProvider ?: "Available"
    else -> "Not available"
}

private fun virtualStatus(state: UiState, env: Environment): String = when {
    state.scanningVirtual || env.checking -> "Checking…"
    state.virtualInstalls.isNotEmpty() -> "Found"
    !env.checked && state.virtualReport.isEmpty() -> "Not checked"
    else -> "Not found"
}
