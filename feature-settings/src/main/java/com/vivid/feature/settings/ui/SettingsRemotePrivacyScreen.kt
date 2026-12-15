package com.vivid.feature.settings.ui

import com.vivid.feature.settings.R
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.vivid.core.data.AppSettings

/**
 * Kategorie „Remote & Datenschutz“: Web-Remote-Control (LAN-Server, Token,
 * Berechtigung) und Sentry-Fehlerberichte (Opt-out).
 */
@Composable
fun SettingsRemotePrivacyScreen(
    uiState: AppSettings,
    viewModel: SettingsViewModel,
    remoteControl: RemoteControlInfo,
    onBack: () -> Unit,
    agentControls: @Composable () -> Unit = {},
) {
    val context = LocalContext.current

    // Ab Android 17 (API 37, targetSdk 37) braucht die Web-Remote-Control die
    // ACCESS_LOCAL_NETWORK-Runtime-Berechtigung. Wird sie hier erteilt, wird
    // der LAN-Server neu gestartet, damit er sie übernimmt.
    val localNetworkPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            viewModel.restartRemoteControlServer()
        }
    }
    val needsLocalNetworkPermission =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_LOCAL_NETWORK,
            ) != PackageManager.PERMISSION_GRANTED

    SettingsSectionScaffold(
        title = stringResource(R.string.cat_remote_title),
        onBack = onBack,
        onSave = viewModel::saveSettings,
    ) {
        // Web-Remote-Control: Zugangsdaten für den LAN-Server
        Text(stringResource(R.string.remote_section_title), style = MaterialTheme.typography.titleLarge)
        if (remoteControl.token.isNotBlank()) {
            Text(
                text = stringResource(R.string.remote_reachable_desc, remoteControl.port),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (remoteControl.isFallbackPort) {
                // Fallback-Kette aktiv: deutlicher Hinweis auf den Ausweichport.
                Text(
                    text = stringResource(R.string.remote_fallback_port_desc, remoteControl.port),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            OutlinedTextField(
                value = remoteControl.token,
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.remote_token_label)) },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                text = stringResource(R.string.remote_token_loading),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (needsLocalNetworkPermission) {
            OutlinedButton(
                onClick = { localNetworkPermissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.remote_permission_button))
            }
        }

        // Web-Remote-Control Autostart (Kill-Switch gegen belegten Port 8080)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.remote_control_autostart_toggle), modifier = Modifier.weight(1f))
            Switch(
                checked = uiState.remoteControlEnabled,
                onCheckedChange = viewModel::onRemoteControlEnabledChange,
            )
        }
        Text(
            text = stringResource(R.string.remote_control_autostart_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        agentControls()

        // Datenschutz: Sentry-Fehlerberichte an/aus (Opt-out, Default: an)
        Text(stringResource(R.string.privacy_section_title), style = MaterialTheme.typography.titleLarge)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.privacy_sentry_toggle), modifier = Modifier.weight(1f))
            Switch(
                checked = uiState.sentryEnabled,
                onCheckedChange = viewModel::onSentryEnabledChange,
            )
        }
        Text(
            text = stringResource(R.string.privacy_sentry_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
