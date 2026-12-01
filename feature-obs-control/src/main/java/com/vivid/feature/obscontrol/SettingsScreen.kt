package com.vivid.feature.obscontrol

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.hilt.navigation.compose.hiltViewModel
import com.vivid.core.ui.theme.VividSpacing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    // Collect the UI state from the ViewModel in a lifecycle-aware manner.
    val uiState by viewModel.uiState.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(VividSpacing.x4),
        verticalArrangement = Arrangement.spacedBy(VividSpacing.x4),
    ) {
        // The OutlinedTextFields now get their labels from strings.xml.
        OutlinedTextField(
            value = uiState.host,
            onValueChange = viewModel::onHostChanged,
            label = { Text(stringResource(id = R.string.obs_settings_host_label)) },
            modifier = Modifier.fillMaxWidth(),
            readOnly = uiState.isSaving,
            singleLine = true,
        )

        OutlinedTextField(
            value = uiState.port,
            onValueChange = viewModel::onPortChanged,
            label = { Text(stringResource(id = R.string.obs_settings_port_label)) },
            modifier = Modifier.fillMaxWidth(),
            readOnly = uiState.isSaving,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
        )

        OutlinedTextField(
            value = uiState.password,
            onValueChange = viewModel::onPasswordChanged,
            label = { Text(stringResource(id = R.string.obs_settings_password_label)) },
            modifier = Modifier.fillMaxWidth(),
            readOnly = uiState.isSaving,
            singleLine = true,
            // Hide password characters from the user.
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(id = R.string.obs_settings_tls_label),
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = uiState.useTls,
                onCheckedChange = viewModel::onUseTlsChanged,
                enabled = !uiState.isSaving,
            )
        }

        // QR-Code-Import: OBS-Connect-Info-QR (obsws://host:port/password) einfügen
        // und übernehmen — Host/Port/Passwort werden vorausgefüllt.
        OutlinedTextField(
            value = uiState.qrInput,
            onValueChange = viewModel::onQrInputChanged,
            label = { Text(stringResource(id = R.string.obs_settings_qr_label)) },
            modifier = Modifier.fillMaxWidth(),
            readOnly = uiState.isSaving,
            singleLine = true,
        )

        uiState.qrMessageRes?.let { messageRes ->
            Text(
                text = stringResource(messageRes),
                color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Button(
            onClick = { viewModel.importFromQrCode(uiState.qrInput) },
            modifier = Modifier.fillMaxWidth(),
            enabled = !uiState.isSaving && uiState.qrInput.isNotBlank(),
        ) {
            Text(stringResource(id = R.string.obs_settings_qr_import_button))
        }

        // Spacer to push the save button to the bottom.
        Spacer(modifier = Modifier.weight(1f))

        Button(
            onClick = viewModel::saveObsSettings,
            modifier = Modifier.fillMaxWidth(),
            // The button is disabled while the save operation is in progress.
            enabled = !uiState.isSaving,
        ) {
            if (uiState.isSaving) {
                // Show a progress indicator during the save operation.
                CircularProgressIndicator(modifier = Modifier.size(VividSpacing.x6))
            } else {
                Text(stringResource(id = R.string.obs_settings_save_button))
            }
        }
    }
}
