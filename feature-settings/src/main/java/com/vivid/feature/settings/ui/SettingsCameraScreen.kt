package com.vivid.feature.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.navigation.compose.hiltViewModel
import com.vivid.core.data.CameraControlSettings
import com.vivid.core.data.CameraMode
import com.vivid.core.ui.theme.VividSpacing
import com.vivid.feature.settings.R
import com.vivid.feature.streaming.CameraModeNotice

/**
 * Einstellungen für die manuelle Kamera-Steuerung.
 *
 * Bietet:
 * - Fokus-Slider (0.0 = Unendlich, höhere Werte = näher)
 * - Linsen-Auswahl (Ultraweit/Weit/Tele)
 *
 * Die tatsächliche Kamera-Steuerung erfolgt über die StreamingEngine.
 *
 * Bewusst KEIN eigener `verticalScroll` in diesem Screen: Er steckt im
 * scrollbaren `SettingsSectionScaffold`. Ein zweiter, ungebundener
 * verticalScroll wurde hier mit unendlicher Maximalhöhe gemessen
 * (IllegalStateException „Vertically scrollable component was measured with
 * an infinity maximum height constraints“) — Issue #215 / Sentry VIVID-36,
 * Crash-Fenster v0.5.10-beta..v0.5.12-beta (versionCode 5102–5122), still
 * entschärft in 009972ad (Ab v0.5.13-beta), CrashAdvisory-Eintrag
 * CAM-FOCUS-INFINITE-SCROLL. Regressionstest:
 * SettingsSubScreensRobolectricTest
 * („camera screen contains exactly one scrollable without nested scroll“).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsCameraScreen(
    onBack: () -> Unit = {},
    onSave: () -> Unit = {},
    viewModel: SettingsCameraViewModel = hiltViewModel(),
    cameraModeUi: CameraModeUiState = CameraModeUiState(),
    onCameraModeChange: (CameraMode) -> Unit = {},
    controlsUi: CameraControlsUiState = CameraControlsUiState(),
    onControlsChange: ((CameraControlSettings) -> CameraControlSettings) -> Unit = {},
) {
    var zoomOpen by rememberSaveable { mutableStateOf(false) }
    if (zoomOpen) {
        CameraZoomScreen(controlsUi, { zoomOpen = false }, onControlsChange)
        return
    }
    val focusDistance by viewModel.focusDistance.collectAsState()
    val hasManualFocus by viewModel.hasManualFocus.collectAsState()
    val availableLenses by viewModel.availableLenses.collectAsState()
    val currentLensId by viewModel.currentLensId.collectAsState()

    SettingsSectionScaffold(
        title = stringResource(R.string.camera_section_title),
        onBack = onBack,
        onSave = onSave,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(VividSpacing.x4),
            verticalArrangement = Arrangement.spacedBy(VividSpacing.x4),
        ) {
            // --- Manual Focus ---
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                ),
            ) {
                Column(
                    modifier = Modifier.padding(VividSpacing.x4),
                    verticalArrangement = Arrangement.spacedBy(VividSpacing.x2),
                ) {
                    Text(
                        text = stringResource(R.string.camera_focus_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Normal,
                    )
                    Text(
                        text = stringResource(R.string.camera_focus_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (hasManualFocus) {
                        // Focus Slider: 0.0 = Unendlich, 10.0 = Makro
                        Slider(
                            value = focusDistance,
                            onValueChange = { viewModel.setFocusDistance(it) },
                            valueRange = 0f..10f,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.camera_focus_far),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(R.string.camera_focus_near),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.camera_focus_not_supported),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            // --- Lens Selection ---
            if (availableLenses.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(VividSpacing.x4),
                        verticalArrangement = Arrangement.spacedBy(VividSpacing.x2),
                    ) {
                        Text(
                            text = stringResource(R.string.camera_lens_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Normal,
                        )
                        Text(
                            text = stringResource(R.string.camera_lens_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        Spacer(modifier = Modifier.height(VividSpacing.x1))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
                        ) {
                            availableLenses.forEach { lens ->
                                FilterChip(
                                    selected = lens.id == currentLensId,
                                    onClick = { viewModel.selectLens(lens.id) },
                                    label = { Text(text = lens.displayName, fontWeight = FontWeight.Normal) },
                                )
                            }
                        }
                    }
                }
            }
            CameraAdditionalControls(controlsUi, { zoomOpen = true }, onControlsChange)
            CameraModeSection(cameraModeUi, onCameraModeChange)
        }
    }
}

@Composable
fun SettingsCameraRoute(onBack: () -> Unit) {
    val modeViewModel: SettingsCameraModeViewModel = hiltViewModel()
    val state by modeViewModel.uiState.collectAsState()
    val controlsViewModel: SettingsCameraControlsViewModel = hiltViewModel()
    val controls by controlsViewModel.uiState.collectAsState()
    SettingsCameraScreen(
        onBack = onBack,
        onSave = onBack,
        cameraModeUi = state,
        onCameraModeChange = modeViewModel::selectMode,
        controlsUi = controls,
        onControlsChange = controlsViewModel::update,
    )
}

@Composable
internal fun CameraModeSection(state: CameraModeUiState, onChange: (CameraMode) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(VividSpacing.x4), verticalArrangement = Arrangement.spacedBy(VividSpacing.x2)) {
            Text(stringResource(R.string.camera_mode_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Normal)
            Text(stringResource(R.string.camera_mode_description), style = MaterialTheme.typography.bodySmall)
            CameraMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.selected == mode,
                    enabled = !state.locked && (mode == CameraMode.STANDARD || state.experimentalSupported),
                    onClick = { onChange(mode) },
                    label = { Text(stringResource(if (mode == CameraMode.STANDARD) R.string.camera_mode_standard else R.string.camera_mode_experimental), fontWeight = FontWeight.Normal) },
                    modifier = Modifier.testTag("camera_mode_" + mode.name),
                )
            }
            if (state.locked) Text(stringResource(R.string.camera_mode_locked), style = MaterialTheme.typography.bodySmall)
            if (!state.experimentalSupported) Text(stringResource(R.string.camera_mode_unsupported), style = MaterialTheme.typography.bodySmall)
            state.status.applied?.let { mode ->
                Text(
                    stringResource(
                        R.string.camera_mode_applied,
                        stringResource(
                            if (mode == CameraMode.STANDARD) R.string.camera_mode_standard else R.string.camera_mode_experimental,
                        ),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                if (state.measuredFps == null) {
                    stringResource(R.string.camera_mode_fps_pending)
                } else {
                    stringResource(R.string.camera_mode_measured_fps, state.measuredFps)
                },
                style = MaterialTheme.typography.bodySmall,
            )
            state.status.notice?.let {
                Text(
                    stringResource(
                        when (it) {
                            CameraModeNotice.UNSUPPORTED -> R.string.camera_mode_fallback_unsupported
                            CameraModeNotice.PREPARATION_FAILED -> R.string.camera_mode_fallback_preparation
                            CameraModeNotice.CAPTURE_FAILED -> R.string.camera_mode_capture_failed
                            CameraModeNotice.RECORDING_FAILED -> R.string.camera_mode_recording_failed
                            CameraModeNotice.DEVICE_FALLBACK -> R.string.camera_device_fallback
                            CameraModeNotice.DEVICE_FAILED -> R.string.camera_device_failed
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
