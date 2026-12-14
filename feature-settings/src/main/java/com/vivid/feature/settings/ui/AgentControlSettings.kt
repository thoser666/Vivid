package com.vivid.feature.settings.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vivid.core.coroutines.rethrowCancellation
import com.vivid.core.remote.AgentControlServer
import com.vivid.core.remote.AgentPermission
import com.vivid.feature.settings.R
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AgentControlSettingsViewModel @Inject constructor(
    private val server: AgentControlServer,
) : ViewModel() {
    val connection = server.connection
    var permissions by mutableStateOf(setOf(AgentPermission.READ))
        private set
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    fun setPermission(permission: AgentPermission, enabled: Boolean) {
        permissions = if (enabled) permissions + permission else permissions - permission
    }

    fun start() = update { server.start(permissions) }
    fun stop() = update { server.stop() }

    private fun update(operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        viewModelScope.launch {
            try {
                operation()
            } catch (failure: Exception) {
                failure.rethrowCancellation()
                failed = true
            } finally {
                busy = false
            }
        }
    }
}

@Composable
fun AgentControlSettings(viewModel: AgentControlSettingsViewModel = hiltViewModel()) {
    val connection by viewModel.connection.collectAsState()
    val active = connection
    Text(stringResource(R.string.agent_title), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.agent_description), style = MaterialTheme.typography.bodySmall)
    if (active == null) {
        for (permission in AgentPermission.entries) {
            val checked = permission in viewModel.permissions
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(
                    value = checked,
                    enabled = !viewModel.busy,
                    role = Role.Checkbox,
                    onValueChange = { viewModel.setPermission(permission, it) },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = checked, onCheckedChange = null, enabled = !viewModel.busy)
                Text(
                    stringResource(
                        when (permission) {
                            AgentPermission.READ -> R.string.agent_scope_read
                            AgentPermission.CONFIGURE -> R.string.agent_scope_configure
                            AgentPermission.LIVE -> R.string.agent_scope_live
                            AgentPermission.OBS -> R.string.agent_scope_obs
                            AgentPermission.CREDENTIALS -> R.string.agent_scope_credentials
                            AgentPermission.DIAGNOSTICS -> R.string.agent_scope_diagnostics
                            AgentPermission.PREVIEW -> R.string.agent_scope_preview
                        },
                    ),
                )
            }
        }
        OutlinedButton(
            onClick = viewModel::start,
            enabled = !viewModel.busy && viewModel.permissions.isNotEmpty(),
        ) { Text(stringResource(R.string.agent_start)) }
    } else {
        Text(stringResource(R.string.agent_port, active.port))
        OutlinedTextField(
            value = active.token,
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(R.string.remote_token_label)) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(onClick = viewModel::stop, enabled = !viewModel.busy) {
            Text(stringResource(R.string.agent_stop))
        }
    }
    if (viewModel.failed) Text(stringResource(R.string.agent_error), color = MaterialTheme.colorScheme.error)
}
