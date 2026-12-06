package com.vivid.feature.settings.ui

import com.vivid.core.ui.theme.VividSpacing
import com.vivid.feature.settings.R
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import com.vivid.core.data.UiMode
import com.vivid.core.update.UpdateCheckResult
import com.vivid.core.ui.LocalWindowWidthClass
import com.vivid.core.ui.adaptiveContentMaxWidth
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Einstellungen — Kategorie-Übersicht (wie die Settings-Struktur von Moblin):
 * Kacheln führen in die jeweiligen Sub-Screens, in denen die Felder
 * bearbeitet und gespeichert werden. Der Easy-Modus reduziert die Auswahl
 * auf die Grundlagen; der Studio-Modus zeigt alle Produktionsbereiche.
 *
 * Routen der Sub-Screens (siehe MainActivity):
 *  - settings_streaming  → Streaming & OBS
 *  - settings_appearance → Darstellung (Design-Modus + Akzentfarbe)
 *  - settings_overlays   → Overlays & Widgets
 *  - settings_chatbot    → Chat-Bot & KI
 *  - settings_remote     → Remote & Datenschutz
 *  - settings_about      → Über & Updates
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    navController: NavHostController,
    installedVersionName: String = "",
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val updateState by viewModel.updateState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val savedMessage = stringResource(R.string.settings_saved_snackbar)

    // Einmaliger Update-Check beim Öffnen der Einstellungen (für den Obtainium-Test).
    LaunchedEffect(key1 = installedVersionName) {
        viewModel.checkForUpdates(installedVersionName)
    }

    // Lauscht auf das saveEvent vom ViewModel (Speichern in einem Sub-Screen).
    LaunchedEffect(key1 = Unit) {
        viewModel.saveEvent.collectLatest {
            // Zeige eine Bestätigung an
            scope.launch {
                snackbarHostState.showSnackbar(savedMessage)
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { paddingValues ->
        // Adaptive Layout-Basis: siehe SettingsSectionScaffold (Expanded-
        // Fenster kappen den Inhalt auf 600 dp und zentrieren).
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
        Column(
            modifier = Modifier
                // Kappe inkl. Gutter (M3-Konvention): widthIn VOR
                // fillMaxWidth - erst der Cap, dann das Fuellen der
                // gekappten Constraints (sonst dominiert fillMax*).
                .widthIn(max = adaptiveContentMaxWidth(LocalWindowWidthClass.current))
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(paddingValues)
                .padding(VividSpacing.x4)
                .testTag("settings_overview_content"),
            verticalArrangement = Arrangement.spacedBy(VividSpacing.x4),
        ) {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                text = stringResource(R.string.settings_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            UiModeSelector(uiState.uiMode, viewModel::onUiModeChange)

            SettingsCategories.visibleFor(uiState.uiMode).forEach { category ->
                CategoryCard(
                    title = stringResource(
                        if (uiState.uiMode == UiMode.EASY && category.route == "settings_streaming") {
                            R.string.cat_streaming_easy_title
                        } else category.titleRes,
                    ),
                    subtitle = stringResource(category.subtitleRes),
                    icon = category.icon,
                    onClick = { navController.navigate(category.route) },
                )
            }

            // Version + Update-Status — direkt auf der Übersicht sichtbar
            if (installedVersionName.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
                ) {
                    Text(
                        text = stringResource(R.string.settings_version, installedVersionName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    when (val result = updateState.result) {
                        is UpdateCheckResult.UpdateAvailable -> {
                            Text(
                                text = stringResource(R.string.settings_update_available, result.latestVersion),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        is UpdateCheckResult.UpToDate -> {
                            Text(
                                text = stringResource(R.string.settings_up_to_date),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        else -> Unit // Checking / Fehler: still bleiben
                    }
                }
            }

        }
        }
    }
}


@Composable
private fun UiModeSelector(
    uiMode: UiMode,
    onModeChange: (UiMode) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(VividSpacing.x2)) {
        Text(
            text = stringResource(R.string.settings_ui_mode_title),
            style = MaterialTheme.typography.titleMedium,
        )
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth().testTag("ui_mode_selector"),
        ) {
            UiMode.entries.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = uiMode == mode,
                    onClick = { onModeChange(mode) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = UiMode.entries.size),
                    modifier = Modifier.testTag(if (mode == UiMode.EASY) "ui_mode_easy" else "ui_mode_studio"),
                    label = {
                        Text(
                            stringResource(
                                if (mode == UiMode.EASY) R.string.settings_ui_mode_easy else R.string.settings_ui_mode_studio,
                            ),
                        )
                    },
                )
            }
        }
        Text(
            text = stringResource(
                if (uiMode == UiMode.EASY) R.string.settings_ui_mode_easy_desc else R.string.settings_ui_mode_studio_desc,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CategoryCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(VividSpacing.x4),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VividSpacing.x3),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
