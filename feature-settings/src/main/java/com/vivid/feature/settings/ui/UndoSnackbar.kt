package com.vivid.feature.settings.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult

/**
 * Undo-Variante der Snackbar: zeigt [message] mit [actionLabel] und meldet, ob
 * der Nutzer die Aktion gewählt hat.
 *
 * Der Vertrag ist bewusst als Erweiterung formuliert statt als eigener Host:
 * die Snackbar hängt am `Scaffold` des jeweiligen Screens, und der Aufrufer
 * entscheidet, was „rückgängig" bedeutet (Snapshot wiederherstellen, Datei
 * zurückholen, Eintrag erneut schreiben). `SnackbarDuration.Long` gibt genug
 * Zeit, die Aktion zu treffen, ohne die nächste Interaktion zu blockieren.
 *
 * Ein `false` heißt nicht „Fehler", sondern „abgelaufen oder weggewischt" —
 * der Aufrufer lässt die Löschung dann bestehen.
 *
 * @return true, wenn [SnackbarResult.ActionPerformed] gewählt wurde.
 */
suspend fun SnackbarHostState.showUndoSnackbar(
    message: String,
    actionLabel: String,
    duration: SnackbarDuration = SnackbarDuration.Long,
): Boolean = showSnackbar(
    message = message,
    actionLabel = actionLabel,
    duration = duration,
) == SnackbarResult.ActionPerformed
