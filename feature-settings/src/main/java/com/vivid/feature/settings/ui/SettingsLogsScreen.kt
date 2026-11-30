package com.vivid.feature.settings.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.vivid.core.log.LogDates
import com.vivid.core.log.LogEntry
import com.vivid.core.log.LogLevel
import com.vivid.core.ui.components.VividIconButton
import com.vivid.core.ui.theme.VividSpacing
import com.vivid.feature.settings.R
import kotlinx.coroutines.launch

/**
 * Screen-Geometrie dieser Seite — bewusst kein Design-Token (siehe
 * `core/ui/theme/Spacing.kt`), sondern ein Maß, das nur hier gilt.
 */
private val RetentionFieldWidth = 120.dp

/**
 * Kategorie „Logs & Diagnose“: zeigt die App-Logs innerhalb der konfigurierbaren
 * Vorhaltezeit (tägliche Rotation) — Live-Puffer + persistierte Tages-Dateien.
 * Abstürze ([LogEntry.isCrash]) sind deutlich markiert, ein Filter zeigt nur
 * Fehler/Crashes, die Vorhaltezeit ist direkt einstellbar. Kopieren/Teilen/Leeren
 * vom Screen aus; sensible Werte sind durch den Redaktor geschwärzt.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsLogsScreen(
    onBack: () -> Unit,
    viewModel: SettingsLogsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Konfigurationsbewusst gelesen (Lint: LocalContextGetResourceValueCall):
    // context.getString() neben LocalContext.current liefert nach einem
    // Konfigurationswechsel (z. B. Systemschrift) veraltete Strings.
    val clearedMessage = stringResource(R.string.logs_cleared)
    val undoLabel = stringResource(R.string.undo_action)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.cat_logs_title)) },
                navigationIcon = {
                    VividIconButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.settings_back),
                        onClick = onBack,
                    )
                },
            )
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(VividSpacing.x4),
            verticalArrangement = Arrangement.spacedBy(VividSpacing.x3),
        ) {
            // Kopfbereich und Eintraege leben in EINER LazyColumn: bei grosser
            // Systemschrift wird der Kopf sonst so hoch, dass die Liste keine
            // Hoehe mehr bekommt (Eintraege unsichtbar). Mit dem Kopf als
            // erstem Listeneintrag scrollt beides gemeinsam, der Kopf bleibt
            // in Standardgroesse unveraendert.
            LogList(
                logs = state.entries,
                filtersActive = state.errorsOnly || state.searchQuery.isNotBlank(),
                onResetFilters = viewModel::resetFilters,
                onReload = viewModel::reload,
                modifier = Modifier.weight(1f),
                header = {
                    LogsHeader(
                        state = state,
                        onRetentionChange = viewModel::setRetentionDays,
                        onSearchChange = viewModel::setSearchQuery,
                        onToggleErrorsOnly = viewModel::toggleErrorsOnly,
                    )
                },
            )

            // FlowRow statt Row: bei doppelter Systemschrift passten drei
            // gewichtete Buttons nicht mehr nebeneinander, und "Teilen" brach
            // mitten im Wort um. Was nicht mehr passt, rutscht in die naechste
            // Zeile; bei Standardgroesse bleibt alles in einer Reihe.
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
                verticalArrangement = Arrangement.spacedBy(VividSpacing.x1),
            ) {
                Button(
                    onClick = { copyLogs(context, state.entries) },
                    modifier = Modifier.weight(1f),
                    enabled = state.entries.isNotEmpty(),
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null)
                    Text(
                        stringResource(R.string.logs_copy),
                        modifier = Modifier.padding(start = VividSpacing.x1),
                        maxLines = 1,
                    )
                }
                OutlinedButton(
                    onClick = { shareLogs(context, state.entries) },
                    modifier = Modifier.weight(1f),
                    enabled = state.entries.isNotEmpty(),
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null)
                    Text(
                        stringResource(R.string.logs_share),
                        modifier = Modifier.padding(start = VividSpacing.x1),
                        maxLines = 1,
                    )
                }
                OutlinedButton(
                    onClick = {
                        // Löschen ist reversibel: die Snackbar bietet den
                        // Schnappschuss aus Puffer + Tagesdateien zum
                        // Zurückholen an, statt vorher nachzufragen.
                        viewModel.clearLogs()
                        scope.launch {
                            if (snackbarHostState.showUndoSnackbar(clearedMessage, undoLabel)) {
                                viewModel.undoClearLogs()
                            }
                        }
                    },
                    enabled = state.entries.isNotEmpty(),
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null)
                }
            }
        }
    }
}

/**
 * Hinweis, Vorhaltezeit, Suche und Filter ueber der Liste — als erster
 * Listeneintrag gerendert, damit der Kopf bei grosser Systemschrift mitscrollt
 * statt der Liste den Platz wegzunehmen.
 */
@Composable
private fun LogsHeader(
    state: LogsUiState,
    onRetentionChange: (Int) -> Unit,
    onSearchChange: (String) -> Unit,
    onToggleErrorsOnly: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(VividSpacing.x3)) {
        Text(
            text = stringResource(R.string.logs_redacted_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        RetentionField(
            retentionDays = state.retentionDays,
            onRetentionChange = onRetentionChange,
        )

        SearchField(
            query = state.searchQuery,
            onQueryChange = onSearchChange,
        )

        Column(verticalArrangement = Arrangement.spacedBy(VividSpacing.x2)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = !state.errorsOnly,
                    onClick = { if (state.errorsOnly) onToggleErrorsOnly() },
                    label = { Text(stringResource(R.string.logs_filter_all)) },
                )
                FilterChip(
                    selected = state.errorsOnly,
                    onClick = { if (!state.errorsOnly) onToggleErrorsOnly() },
                    label = { Text(stringResource(R.string.logs_filter_errors)) },
                )
            }
            // Eigene Zeile statt `weight(1f)` neben den Chips: bei grosser
            // Systemschrift blieben neben zwei Chips nur wenige dp, und der
            // Satz zerfiel in eine Wortspalte.
            Text(
                text = stringResource(R.string.logs_crash_summary, state.crashCount, state.retentionDays),
                style = MaterialTheme.typography.bodySmall,
                color = if (state.crashCount > 0) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

/** Freitext-Suchfeld über die Log-Nachrichten (case-insensitiv); X leert die Suche. */
@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        label = { Text(stringResource(R.string.logs_search_label)) },
        placeholder = { Text(stringResource(R.string.logs_search_hint)) },
        singleLine = true,
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                VividIconButton(
                    icon = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.logs_search_clear),
                    onClick = { onQueryChange("") },
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * Vorhaltezeit-Feld (1–30 Tage): speichert bei gültiger Eingabe (Enter/Bestätigen).
 *
 * Die Beschriftung steht als eigene Zeile über dem Feld statt als dessen
 * Label: im 120-dp-Feld lief "Vorhaltezeit (Tage)" bei doppelter Systemschrift
 * aus dem Rahmen, und der Hinweistext daneben zerfiel in eine Wortspalte.
 */
@Composable
private fun RetentionField(
    retentionDays: Int,
    onRetentionChange: (Int) -> Unit,
) {
    var text by remember(retentionDays) { mutableStateOf(retentionDays.toString()) }

    Column(verticalArrangement = Arrangement.spacedBy(VividSpacing.x1)) {
        Text(
            text = stringResource(R.string.logs_retention_title),
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { new ->
                    text = new.filter { it.isDigit() }.take(2)
                    text.toIntOrNull()?.let { onRetentionChange(it) }
                },
                singleLine = true,
                modifier = Modifier.width(RetentionFieldWidth).testTag("logs_retention_field"),
            )
            Text(
                text = stringResource(R.string.logs_retention_days_unit),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            text = stringResource(R.string.logs_retention_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Log-Liste inkl. leerem Zustand mit primärer Aktion: sind Filter aktiv,
 * bietet er „Filter zurücksetzen“ (sonst bliebe der Nutzer auf einer leeren
 * Suche sitzen); ohne Filter liest „Aktualisieren“ die Tagesdateien neu ein,
 * etwa nach dem Leeren oder einer Rotation.
 */
@Composable
private fun LogList(
    logs: List<LogEntry>,
    filtersActive: Boolean,
    onResetFilters: () -> Unit,
    onReload: () -> Unit,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit,
) {
    // Neueste zuerst, gruppiert nach Kalendertag (Tages-Sektionen „Heute“/„Gestern“/Datum).
    val grouped = logs.groupBy { LogDates.dayKey(it.timestampMillis) }.toSortedMap(compareByDescending { it })

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            // Test-Naht: UI-Tests scrollen per performScrollToNode gezielt zu
            // Einträgen (LazyColumn komponiert nur sichtbare Items).
            .testTag("logs_list"),
        verticalArrangement = Arrangement.spacedBy(VividSpacing.x05),
    ) {
        item(key = "logs-header") { header() }
        if (logs.isEmpty()) {
            item(key = "logs-empty") {
                Column(verticalArrangement = Arrangement.spacedBy(VividSpacing.x2)) {
                    Text(
                        text = stringResource(R.string.logs_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(
                        onClick = if (filtersActive) onResetFilters else onReload,
                        modifier = Modifier.testTag("logs_empty_action"),
                    ) {
                        Text(
                            stringResource(
                                if (filtersActive) R.string.logs_empty_reset_filters else R.string.logs_empty_reload,
                            ),
                        )
                    }
                }
            }
        } else {
            grouped.forEach { (dayKey, dayEntries) ->
                item(key = "day-$dayKey") {
                    Text(
                        text = dayHeader(dayKey),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = VividSpacing.x2, bottom = VividSpacing.x05),
                    )
                }
                items(dayEntries, key = { it.timestampMillis to it.message }) { entry ->
                    LogRow(entry)
                }
            }
        }
    }
}

@Composable
private fun dayHeader(dayKey: String): String = when {
    LogDates.isToday(dayKey) -> stringResource(R.string.logs_today)
    LogDates.isYesterday(dayKey) -> stringResource(R.string.logs_yesterday)
    else -> LogDates.formatDate(dayKey)
}

/** Eine Log-Zeile; Abstürze sind deutlich markiert (Hintergrund + CRASH-Badge). */
@Composable
private fun LogRow(entry: LogEntry) {
    val background = if (entry.isCrash) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(background)
            .padding(horizontal = VividSpacing.x1, vertical = VividSpacing.x05),
        verticalAlignment = Alignment.Top,
    ) {
        if (entry.isCrash) {
            Text(
                text = stringResource(R.string.logs_crash_badge),
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(end = VividSpacing.x15),
            )
        }
        Text(
            text = entry.format(),
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            color = entry.level.color(),
        )
    }
}

/**
 * Farbe je Log-Stufe: Fehler rot, Warnung orange, Rest gedämpft.
 *
 * Receiver bewusst `LogLevel?`: `LogEntry.level` ist statisch non-null, trägt
 * bei Gson/Unsafe-Einträgen aber zur Laufzeit `null` — mit einem non-null
 * Receiver wirft der generierte Intrinsics-Check beim Componieren eine NPE
 * (VIVID-5H, #433). `null` fällt in den `else`-Zweig (gedämpft), genau wie
 * jede Stufe unter WARN.
 */
@Composable
private fun LogLevel?.color(): Color = when (this) {
    LogLevel.ERROR, LogLevel.ASSERT -> MaterialTheme.colorScheme.error
    LogLevel.WARN -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun copyLogs(context: Context, logs: List<LogEntry>) {
    if (logs.isEmpty()) return
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.logs_clip_label), exportText(logs)))
    Toast.makeText(context, context.getString(R.string.logs_copied), Toast.LENGTH_SHORT).show()
}

private fun shareLogs(context: Context, logs: List<LogEntry>) {
    if (logs.isEmpty()) return
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.logs_share_subject))
        putExtra(Intent.EXTRA_TEXT, exportText(logs))
    }
    context.startActivity(Intent.createChooser(sendIntent, context.getString(R.string.logs_share)))
}

private fun exportText(logs: List<LogEntry>): String =
    logs.joinToString(separator = "\n") { it.format() }
