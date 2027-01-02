package com.vivid.feature.streaming.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.vivid.core.ui.components.VividIconButton
import com.vivid.core.ui.theme.VividSizes
import com.vivid.core.ui.theme.VividSpacing
import com.vivid.feature.playback.StreamPlayer
import com.vivid.feature.streaming.R
import com.vivid.feature.streaming.ReplayItem
import com.vivid.feature.streaming.ReplayLibraryViewModel
import java.text.DateFormat
import java.util.Date

/**
 * Replay-Bibliothek: Liste der gespeicherten MP4-Replays mit Inline-Wiedergabe
 * (Media3-Player), Löschen (einzelnt/alles mit Bestätigung) und Teilen über
 * den System-Share-Sheet (FileProvider).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReplayLibraryScreen(
    navController: NavController,
    viewModel: ReplayLibraryViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val shareTitle = stringResource(R.string.replay_library_share)

    LaunchedEffect(Unit) { viewModel.refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.replay_library_title)) },
                navigationIcon = {
                    VividIconButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.replay_library_back),
                        onClick = { navController.popBackStack() },
                    )
                },
                actions = {
                    if (uiState.items.isNotEmpty()) {
                        VividIconButton(
                            icon = Icons.Filled.DeleteForever,
                            contentDescription = stringResource(R.string.replay_library_delete_all),
                            onClick = viewModel::confirmDeleteAll,
                        )
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when {
                uiState.loading && uiState.items.isEmpty() -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                )

                uiState.items.isEmpty() -> Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(VividSpacing.x4),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(VividSpacing.x3),
                ) {
                    Text(
                        text = stringResource(R.string.replay_library_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                    )
                    // Der leere Zustand nennt den naechsten Schritt und fuehrt
                    // ihn auch aus (Aufnahme startet im Streaming-Screen).
                    FilledTonalButton(onClick = { navController.popBackStack() }) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(VividSizes.iconSm),
                        )
                        Spacer(Modifier.width(VividSpacing.x1))
                        Text(stringResource(R.string.replay_library_empty_action))
                    }
                }

                else -> Column(modifier = Modifier.fillMaxSize()) {
                    uiState.exportResult?.let { result ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = VividSpacing.x4, vertical = VividSpacing.x2),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (result.failed || result.exportedCount == 0) {
                                    stringResource(R.string.replay_library_export_failed)
                                } else {
                                    stringResource(R.string.replay_library_export_done, result.exportedCount)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = viewModel::dismissExportResult) {
                                Text(stringResource(R.string.replay_library_export_ok))
                            }
                        }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(VividSpacing.x4),
                        verticalArrangement = Arrangement.spacedBy(VividSpacing.x3),
                    ) {
                        items(uiState.items, key = { it.file.absolutePath }) { item ->
                            ReplayItemCard(
                                item = item,
                                exporting = uiState.exporting,
                                onPlay = { viewModel.open(item) },
                                onShare = {
                                    viewModel.shareIntent(item)?.let { intent ->
                                        context.startActivity(
                                            android.content.Intent.createChooser(
                                                intent,
                                                shareTitle,
                                            ),
                                        )
                                    }
                                },
                                onDelete = { viewModel.requestDelete(item) },
                                onUseAsSource = { viewModel.useAsSource(item) },
                                onExportClips = { viewModel.exportHighlights(item) },
                            )
                        }
                    }
                }
            }

            // Inline-Player: vollflächig über der Liste, Back/Close kehrt zurück.
            uiState.playing?.let { playing ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                ) {
                    Column {
                        StreamPlayer(
                            streamUrl = playing.file.absolutePath,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f),
                        )
                        TextButton(onClick = viewModel::close) {
                            Text(stringResource(R.string.replay_library_close_player))
                        }
                    }
                }
            }
        }
    }

    // Lösch-Bestätigung (einzelne Datei).
    uiState.deleteCandidate?.let { candidate ->
        AlertDialog(
            onDismissRequest = viewModel::dismissDelete,
            title = { Text(stringResource(R.string.replay_library_delete_title)) },
            text = { Text(stringResource(R.string.replay_library_delete_text, candidate.name)) },
            confirmButton = {
                TextButton(onClick = viewModel::confirmDelete) {
                    Text(stringResource(R.string.replay_library_delete_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissDelete) {
                    Text(stringResource(R.string.replay_library_delete_cancel))
                }
            },
        )
    }

    // „Als Stream-Quelle verwendet“-Bestätigung (Loop-Wiedergabe).
    uiState.usedAsSource?.let { used ->
        AlertDialog(
            onDismissRequest = viewModel::dismissUsedAsSource,
            title = { Text(stringResource(R.string.replay_use_as_source_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.replay_use_as_source_text,
                        used.name,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::dismissUsedAsSource) {
                    Text(stringResource(R.string.replay_use_as_source_ok))
                }
            },
        )
    }
}

@Composable
private fun ReplayItemCard(
    item: ReplayItem,
    exporting: Boolean,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onUseAsSource: () -> Boolean,
    onExportClips: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(VividSpacing.x3)) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(VividSpacing.x05))
            Text(
                text = formatReplayMetadata(item),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (item.highlightCount > 0) {
                Spacer(Modifier.height(VividSpacing.x05))
                Text(
                    text = stringResource(R.string.replay_library_highlights_count, item.highlightCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(VividSpacing.x2))
            Row {
                FilledTonalButton(onClick = onPlay, enabled = item.sizeBytes > 0) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(VividSizes.iconSm),
                    )
                    Spacer(Modifier.width(VividSpacing.x1))
                    Text(stringResource(R.string.replay_library_play))
                }
                Spacer(Modifier.width(VividSpacing.x2))
                VividIconButton(
                    icon = Icons.Filled.Share,
                    contentDescription = stringResource(R.string.replay_library_share),
                    onClick = onShare,
                )
                Spacer(Modifier.width(VividSpacing.x2))
                VividIconButton(
                    icon = Icons.Filled.Cast,
                    contentDescription = stringResource(R.string.replay_use_as_source),
                    onClick = { onUseAsSource() },
                )
                Spacer(Modifier.width(VividSpacing.x2))
                VividIconButton(
                    icon = Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.replay_library_delete),
                    onClick = onDelete,
                )
            }
            if (item.highlightCount > 0) {
                Spacer(Modifier.height(VividSpacing.x2))
                FilledTonalButton(onClick = onExportClips, enabled = !exporting) {
                    Text(stringResource(R.string.replay_library_export_clips))
                }
            }
        }
    }
}

private fun formatReplayMetadata(item: ReplayItem): String =
    "${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(item.lastModified))} · " +
        "${item.sizeBytes / 1024} KB"
