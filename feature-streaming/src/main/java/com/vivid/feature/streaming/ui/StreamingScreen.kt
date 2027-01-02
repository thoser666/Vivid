package com.vivid.feature.streaming.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Surface
import android.view.ViewTreeObserver
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.vivid.core.data.AppSettings
import com.vivid.core.data.AudioChainPresetId
import com.vivid.core.data.AudioChainState
import com.vivid.core.data.MicAudioState
import com.vivid.core.data.MicBypassReason
import com.vivid.core.data.SceneVideoSource
import com.vivid.core.data.StreamScene
import com.vivid.core.data.UiMode
import com.vivid.core.ui.LocalWindowWidthClass
import com.vivid.core.ui.adaptiveControlsMaxWidth
import com.vivid.core.ui.components.VividFilledIconButton
import com.vivid.core.ui.components.VividIconButton
import com.vivid.core.ui.theme.VividSizes
import com.vivid.core.ui.theme.VividSpacing
import com.vivid.feature.chat.twitch.TwitchChannelViewModel
import com.vivid.feature.chat.twitch.TwitchStreamInfo
import com.vivid.feature.streaming.CameraModeNotice
import com.vivid.feature.streaming.CameraModeStatus
import com.vivid.feature.streaming.FocusMode
import com.vivid.feature.streaming.PreflightFinding
import com.vivid.feature.streaming.PreflightFix
import com.vivid.feature.streaming.PreflightPermissions
import com.vivid.feature.streaming.PreflightPreconditions
import com.vivid.feature.streaming.PreflightSession
import com.vivid.feature.streaming.R
import com.vivid.feature.streaming.ReplayState
import com.vivid.feature.streaming.StreamTargetState
import com.vivid.feature.streaming.StreamTargetStatus
import com.vivid.feature.streaming.StreamingEngine
import com.vivid.feature.streaming.StreamingState
import com.vivid.feature.streaming.StreamingViewModel
import com.vivid.feature.streaming.compositor.capture.SceneUsbPermissionActivity
import com.vivid.feature.streaming.preflightFindings
import com.vivid.feature.streaming.preflightPrompt
import com.vivid.feature.streaming.source.VideoSourceKind
import com.vivid.feature.streaming.ui.scene.SceneEditorScreen
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Screen-Geometrie dieser Seite — bewusst kein Design-Token (siehe
 * `core/ui/theme/Spacing.kt`), sondern ein Maß, das nur hier gilt.
 */
private val TopBarInset = 72.dp
private val ControlPanelMaxWidth = 720.dp
private val ControlPanelTopInset = 64.dp
private val OverlayMaxWidth = 560.dp

/** Keep the camera's native output proportions, then crop equally to cover the viewport. */
internal fun cameraPreviewZoom(
    viewportWidth: Float,
    viewportHeight: Float,
    previewAspect: Float,
): Float {
    if (viewportWidth <= 0f || viewportHeight <= 0f || previewAspect <= 0f) return 1f
    val viewportAspect = viewportWidth / viewportHeight
    return maxOf(viewportAspect / previewAspect, previewAspect / viewportAspect)
}

/** Prefer a near-square supported output so a portrait viewport loses less image to cropping. */
internal fun selectPortraitIdlePreviewSize(available: List<IntSize>): IntSize {
    val usable = available.filter { size ->
        size.width > 0 && size.height > 0 &&
            maxOf(size.width, size.height) <= 1920 && minOf(size.width, size.height) >= 720
    }.ifEmpty { available.filter { it.width > 0 && it.height > 0 } }
    return usable.minWithOrNull(
        compareBy<IntSize> { abs(it.width - it.height).toFloat() / maxOf(it.width, it.height) }
            .thenBy { abs(it.width.toLong() * it.height - 1080L * 1080L) },
    ) ?: IntSize(1920, 1080)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StreamingScreen(
    navController: NavController,
    viewModel: StreamingViewModel = hiltViewModel(),
    twitchViewModel: TwitchChannelViewModel = hiltViewModel(),
    onPreviewFullscreenChange: (Boolean) -> Unit = {},
    // Optional local UI overlay. Scene widgets are composed in the encoder GL path.
    // The default slot owns Activity permission prompts; tests may replace it.
    overlayContent: @Composable BoxScope.() -> Unit = { SceneLocationPermission() },
) {
    val streamingEngine = viewModel.streamingEngine
    val streamingState by streamingEngine.streamingState.collectAsStateWithLifecycle()
    val targetStates by streamingEngine.targetStates.collectAsStateWithLifecycle()
    val measuredFps by streamingEngine.measuredEncoderFps.collectAsStateWithLifecycle()
    val streamStartedAtMs by streamingEngine.streamStartedAtMs.collectAsStateWithLifecycle()
    val cameraModeStatus by streamingEngine.cameraModeStatus.collectAsStateWithLifecycle()
    val bitrateDiagnostics by streamingEngine.bitrateDiagnostics.collectAsStateWithLifecycle()
    val activeSourceKind by streamingEngine.activeSourceKind.collectAsStateWithLifecycle()
    val audioChainState by viewModel.audioChainState.collectAsStateWithLifecycle(AudioChainState())
    val audioBusPresetNotice by viewModel.audioBusPresetNotice.collectAsStateWithLifecycle(null)
    val micAudioState by streamingEngine.micAudioState.collectAsStateWithLifecycle(MicAudioState())
    val appSettings by viewModel.appSettings.collectAsStateWithLifecycle(AppSettings())
    val scenes by viewModel.scenes.collectAsStateWithLifecycle(emptyList())
    val activeSceneId by viewModel.activeSceneId.collectAsStateWithLifecycle(null)
    val configIssues by viewModel.configIssues.collectAsStateWithLifecycle()
    var startAttempt by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<PreviewNotice?>(null) }
    var noticeSequence by remember { mutableIntStateOf(0) }
    fun showNotice(text: String, error: Boolean, source: String, persistent: Boolean = false) {
        notice = PreviewNotice(text, error, source, ++noticeSequence, persistent)
    }
    // Der Selbst-Check bleibt als Panel stehen, statt nach drei Sekunden zu
    // verschwinden: vor dem Go-Live schaut niemand auf ein kurzes Banner (#484).
    val context = LocalContext.current
    var permissions by remember { mutableStateOf(readPreflightPermissions(context)) }
    // Ein Start oeffnet das Panel auch dann, wenn nur Laufzeit-Zeilen
    // (Berechtigungen, Preconditions) etwas zu sagen haben.
    var preflightOpen by remember { mutableStateOf(false) }
    val activeScene = scenes.firstOrNull { it.id == activeSceneId }
    // Preconditions vor dem Go-Live (#484): Videoquelle, letzter Zielzustand und
    // ob schon eine Uebertragung laeuft. Nur der laufende Stream blockiert.
    val preflightPreconditions = remember(activeScene, targetStates, streamingState) {
        PreflightPreconditions(
            hasVideoSource = activeScene?.videoSource != SceneVideoSource.EMPTY,
            targetReachable = targetStates.none { it.status == StreamTargetStatus.FAILED },
            streamAlreadyRunning = streamingState is StreamingState.Streaming,
        )
    }
    val preflight = remember(configIssues, bitrateDiagnostics, permissions, preflightPreconditions) {
        preflightFindings(configIssues, bitrateDiagnostics, permissions, preflightPreconditions)
    }
    val preflightBlocking = preflight.any { it.isError }
    // Fehler blockieren den Start; Warnungen verlangen einmal pro App-Session
    // ein bewusstes "Trotzdem starten" (#484).
    val preflightNeedsAcknowledgement = preflight.any { it.isWarning && !PreflightSession.warningsAcknowledged }
    // Selbst-Check- und Encoder-Befunde oeffnen das Panel von selbst; ein
    // geschlossenes Panel bleibt zu, bis sich die Befunde aendern.
    LaunchedEffect(preflight) {
        preflightOpen = preflightPrompt(preflight, PreflightSession.warningsAcknowledged)
    }
    // Auch im Failed-Zustand: dort steht die Encoder-Zeile noch, die den
    // CBR/VBR-Widerspruch des zuletzt vorbereiteten Encoders erklaert (#429).
    val showPreflight = preflightOpen && preflight.isNotEmpty() &&
        (
            streamingState is StreamingState.Idle || streamingState is StreamingState.Preparing ||
                streamingState is StreamingState.Failed
            )
    StreamSessionFeedback(cameraModeStatus, targetStates, streamingState, startAttempt) { text, error, persistent ->
        showNotice(text, error, "session", persistent)
    }
    val twitchState by twitchViewModel.uiState.collectAsStateWithLifecycle()

    val sceneEditor by viewModel.sceneEditor.collectAsStateWithLifecycle()
    val sceneSourceStates by streamingEngine.sceneProducerStates.collectAsStateWithLifecycle()
    val privacyEnabled by viewModel.privacyEnabled.collectAsStateWithLifecycle(false)
    if (appSettings.uiMode == UiMode.STUDIO) {
        sceneEditor?.let { editor ->
            SceneEditorScreen(
                editor, streamingEngine, activeSourceKind, sceneSourceStates,
                scenes.flatMap { it.composition?.sources.orEmpty() }, privacyEnabled,
                viewModel::editScene, viewModel::saveSceneEditor, viewModel::cancelSceneEditor,
                viewModel::grantSceneProjection,
            )
            return
        }
    }

    RefreshTwitchStatus(streamingState, twitchViewModel)

    // MainActivity requests capture permissions once on the first app launch.
    // Navigation to this screen never repeats a denied request; Start can retry.
    // The idle preview still requires an actual camera grant.
    val displayRotationDegrees = rememberDisplayRotation()
    var permissionDenied by remember { mutableStateOf(false) }
    val requestPermissionsAndStart = rememberStreamStartAction(viewModel, streamingEngine) { granted ->
        permissionDenied = !granted
        permissions = readPreflightPermissions(context)
    }

    val permissionMessage = stringResource(R.string.streaming_permission_required)
    LaunchedEffect(permissionDenied, startAttempt) {
        if (permissionDenied) {
            showNotice(permissionMessage, true, "permission")
        } else if (notice?.source == "permission") notice = null
    }
    val busPresetNoticeMessage = stringResource(R.string.streaming_audio_bus_preset_unavailable)
    LaunchedEffect(audioBusPresetNotice) {
        if (audioBusPresetNotice != null) {
            showNotice(busPresetNoticeMessage, false, "audio_bus")
            viewModel.dismissAudioBusPresetNotice()
        }
    }
    val requestPermissionsAndRecord = rememberRecordingAction(viewModel) { message ->
        showNotice(message, true, "recording")
    }

    StartGrantedIdlePreview(streamingEngine, context)

    val requestScreenCapture = rememberScreenCaptureAction(viewModel)

    val requestVideoPicker = rememberVideoPickerAction(streamingEngine)
    val selectScene = rememberSceneSelectionAction(viewModel, scenes)

    RefreshStreamingScreenOnResume(viewModel, streamingEngine) {
        permissions = readPreflightPermissions(context)
    }

    var controlsExpanded by remember { mutableStateOf(false) }
    val previewFullscreen = !controlsExpanded
    SideEffect { onPreviewFullscreenChange(previewFullscreen) }

    val preflightOverlay: @Composable BoxScope.() -> Unit = {
        if (showPreflight) {
            StreamPreflightPanel(
                findings = preflight,
                canStartAnyway = !preflightBlocking && preflight.any { it.isWarning },
                onStartAnyway = {
                    PreflightSession.warningsAcknowledged = true
                    preflightOpen = false
                    requestPermissionsAndStart()
                },
                onFix = { fix ->
                    when (fix) {
                        PreflightFix.STREAM_SETTINGS -> {
                            preflightOpen = false
                            navController.navigate("settings_route")
                        }
                        PreflightFix.APP_SETTINGS -> context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            ),
                        )
                    }
                },
                onDismiss = { preflightOpen = false },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    val startStreamClick = {
        startAttempt++
        // #484: Fehler blockieren den Start, Warnungen verlangen einmal pro
        // Session ein bewusstes "Trotzdem starten".
        if (preflightBlocking || preflightNeedsAcknowledgement) {
            preflightOpen = true
        } else {
            requestPermissionsAndStart()
        }
    }

    Scaffold(
        // The preview uses the cutout area; only controls avoid the camera hole.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { paddingValues ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            val density = LocalDensity.current
            val previewSize = with(density) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
            CameraPreviewHost(streamingEngine, activeSourceKind, previewSize, displayRotationDegrees)

            when (appSettings.uiMode) {
                UiMode.EASY -> EasyModeContent(
                    notice = notice,
                    onDismissNotice = { dismissed -> if (notice == dismissed) notice = null },
                    streamingState = streamingState,
                    onStop = viewModel::stopStream,
                    onStart = startStreamClick,
                    onSettings = { navController.navigate("settings_route") },
                    streamingEngine = streamingEngine,
                    navController = navController,
                    controlsExpanded = controlsExpanded,
                    onControlsExpandedChange = { controlsExpanded = it },
                    onScreenCapture = requestScreenCapture,
                    onVideoPicker = { requestVideoPicker() },
                    audioChainState = audioChainState,
                    micAudioState = micAudioState,
                    onToggleMicMute = viewModel::setMicMuted,
                    onSelectAudioPreset = viewModel::selectAudioPreset,
                    panelContent = preflightOverlay,
                )
                UiMode.STUDIO -> StudioModeContent(
                    notice = notice,
                    onDismissNotice = { dismissed -> if (notice == dismissed) notice = null },
                    streamingState = streamingState,
                    onStop = viewModel::stopStream,
                    onStart = startStreamClick,
                    onSettings = { navController.navigate("settings_route") },
                    scenes = scenes,
                    activeSceneId = activeSceneId,
                    appSettings = appSettings,
                    streamingEngine = streamingEngine,
                    activeSourceKind = activeSourceKind,
                    onSelectScene = selectScene,
                    streamInfo = twitchState.streamInfo,
                    navController = navController,
                    controlsExpanded = controlsExpanded,
                    onControlsExpandedChange = { controlsExpanded = it },
                    onRecord = requestPermissionsAndRecord,
                    onScreenCapture = requestScreenCapture,
                    onVideoPicker = { requestVideoPicker() },
                    onEditScene = { scenes.firstOrNull { it.id == activeSceneId }?.let(viewModel::openSceneEditor) },
                    audioChainState = audioChainState,
                    micAudioState = micAudioState,
                    onToggleMicMute = viewModel::setMicMuted,
                    onSelectAudioPreset = viewModel::selectAudioPreset,
                    panelContent = preflightOverlay,
                )
            }

            // Chat-Overlay + Widgets: als Slot ausgelagert (siehe Parameter-Doku).
            overlayContent()

            if (appSettings.uiMode == UiMode.STUDIO && streamingState is StreamingState.Streaming) {
                StreamStatusOverlay(
                    fps = measuredFps,
                    bitrateKbps = currentStreamBitrateKbps(targetStates),
                    startedAtMs = streamStartedAtMs,
                    showFps = appSettings.localOverlays.showFps,
                    showDuration = appSettings.localOverlays.showDuration,
                    showBitrate = appSettings.localOverlays.showBitrate,
                    modifier = Modifier.align(Alignment.TopStart)
                        .windowInsetsPadding(WindowInsets.displayCutout)
                        .padding(start = VividSpacing.x4, top = ControlPanelTopInset),
                )
            }
        }
    }
}

@Composable
private fun PreviewOverlayFrame(
    notice: PreviewNotice?,
    onDismissNotice: (PreviewNotice) -> Unit,
    onSettings: () -> Unit,
    bottomContent: @Composable ColumnScope.() -> Unit,
    topContent: @Composable BoxScope.(Dp) -> Unit,
    panelContent: @Composable BoxScope.() -> Unit = {},
) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().zIndex(1f).windowInsetsPadding(WindowInsets.displayCutout),
    ) {
        val density = LocalDensity.current
        val topButtonMaxWidth = maxWidth / 2 - VividSpacing.x5
        var bottomControlsHeight by remember { mutableIntStateOf(0) }
        Box(
            Modifier.fillMaxSize().padding(
                top = TopBarInset,
                bottom = with(density) { bottomControlsHeight.toDp() },
            ),
            contentAlignment = Alignment.Center,
        ) {
            notice?.let { message ->
                TransientPreviewMessage(message, onDismiss = { onDismissNotice(message) })
            }
            // Selbst-Check-Panel (#484): zwischen Top-Leiste und Startleiste.
            panelContent()
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .onSizeChanged { bottomControlsHeight = it.height }
                .padding(
                    start = VividSpacing.x4,
                    end = VividSpacing.x4,
                    bottom = if (maxWidth > maxHeight) VividSpacing.x4 else VividSizes.touchTargetMin,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(VividSpacing.x3),
        ) {
            bottomContent()
        }
        topContent(topButtonMaxWidth)
        VividFilledIconButton(
            onClick = onSettings,
            modifier = Modifier.align(Alignment.TopEnd)
                .padding(top = VividSpacing.x3, end = VividSpacing.x4)
                .testTag("open_settings"),
        ) {
            Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.streaming_settings_content_desc))
        }
    }
}

@Composable
private fun EasyModeContent(
    notice: PreviewNotice?,
    onDismissNotice: (PreviewNotice) -> Unit,
    streamingState: StreamingState,
    onStop: () -> Unit,
    onStart: () -> Unit,
    onSettings: () -> Unit,
    streamingEngine: StreamingEngine,
    navController: NavController,
    controlsExpanded: Boolean,
    onControlsExpandedChange: (Boolean) -> Unit,
    onScreenCapture: () -> Unit,
    onVideoPicker: () -> Unit,
    audioChainState: AudioChainState,
    micAudioState: MicAudioState,
    onToggleMicMute: (Boolean) -> Unit,
    onSelectAudioPreset: (String) -> Unit,
    panelContent: @Composable BoxScope.() -> Unit = {},
) {
    PreviewOverlayFrame(
        notice = notice,
        onDismissNotice = onDismissNotice,
        onSettings = onSettings,
        panelContent = panelContent,
        bottomContent = {
            MicAudioControls(
                state = micAudioState,
                document = audioChainState.document,
                onMutedChange = onToggleMicMute,
                modifier = Modifier.fillMaxWidth(),
            )
            StreamStartButton(streamingState, onStop = onStop, onStart = onStart)
        },
        topContent = { topButtonMaxWidth ->
            StreamingControlsMenu(
                streamingEngine,
                navController,
                topButtonMaxWidth,
                controlsExpanded = controlsExpanded,
                onControlsExpandedChange = onControlsExpandedChange,
                studioMode = false,
                onRecord = {},
                onScreenCapture = onScreenCapture,
                onVideoPicker = onVideoPicker,
                onEditScene = {},
                audioChainState = audioChainState,
                onSelectAudioPreset = onSelectAudioPreset,
            )
        },
    )
}

@Composable
private fun StudioModeContent(
    notice: PreviewNotice?,
    onDismissNotice: (PreviewNotice) -> Unit,
    streamingState: StreamingState,
    onStop: () -> Unit,
    onStart: () -> Unit,
    onSettings: () -> Unit,
    scenes: List<StreamScene>,
    activeSceneId: String?,
    appSettings: AppSettings,
    streamingEngine: StreamingEngine,
    activeSourceKind: VideoSourceKind,
    onSelectScene: (StreamScene) -> Unit,
    streamInfo: TwitchStreamInfo?,
    navController: NavController,
    controlsExpanded: Boolean,
    onControlsExpandedChange: (Boolean) -> Unit,
    onRecord: () -> Unit,
    onScreenCapture: () -> Unit,
    onVideoPicker: () -> Unit,
    onEditScene: () -> Unit,
    audioChainState: AudioChainState,
    micAudioState: MicAudioState,
    onToggleMicMute: (Boolean) -> Unit,
    onSelectAudioPreset: (String) -> Unit,
    panelContent: @Composable BoxScope.() -> Unit = {},
) {
    PreviewOverlayFrame(
        notice = notice,
        onDismissNotice = onDismissNotice,
        onSettings = onSettings,
        panelContent = panelContent,
        bottomContent = {
            PreviewSelectionControls(
                scenes,
                activeSceneId,
                appSettings.cameraControls,
                streamingEngine,
                activeSourceKind,
                onSelectScene,
                showZoom = appSettings.localOverlays.showZoom,
                showScenes = appSettings.localOverlays.showScenes,
                modifier = Modifier.align(Alignment.End).widthIn(max = ControlPanelMaxWidth),
            )
            MicAudioControls(
                state = micAudioState,
                document = audioChainState.document,
                onMutedChange = onToggleMicMute,
                modifier = Modifier.fillMaxWidth(),
            )
            StreamStartButton(streamingState, onStop = onStop, onStart = onStart)
        },
        topContent = { topButtonMaxWidth ->
            // Twitch-Status: Viewerzahl und Stream-Metadaten als kompakte Anzeige.
            streamInfo?.let { info ->
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = VividSpacing.x3),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = VividSpacing.x3, vertical = VividSpacing.x2),
                        horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(pluralStringResource(R.plurals.twitch_viewers_count, info.viewerCount, info.viewerCount))
                        Text(
                            text = info.category.ifBlank { info.title },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            StreamingControlsMenu(
                streamingEngine,
                navController,
                topButtonMaxWidth,
                controlsExpanded = controlsExpanded,
                onControlsExpandedChange = onControlsExpandedChange,
                studioMode = true,
                onRecord = onRecord,
                onScreenCapture = onScreenCapture,
                onVideoPicker = onVideoPicker,
                onEditScene = onEditScene,
                audioChainState = audioChainState,
                onSelectAudioPreset = onSelectAudioPreset,
            )
        },
    )
}

@Composable
private fun StartGrantedIdlePreview(streamingEngine: StreamingEngine, context: Context) {
    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            streamingEngine.startIdlePreviewIfReady()
        }
    }
}

/** Popups and sheets own a window; their navigation buttons must stay available too. */
@Composable
private fun MenuSystemBarsEffect() {
    val view = LocalView.current
    val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        ?: LocalActivity.current?.window
    DisposableEffect(view, window) {
        fun showBars() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                showMenuSystemBars(view)
            } else {
                window?.let { showLegacyMenuSystemBars(view, it) }
            }
        }
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) showBars()
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        showBars()
        onDispose {
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
        }
    }
}

/** A popup's platform controller belongs to its own window, rather than the Activity. */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
internal fun showMenuSystemBars(view: android.view.View) {
    view.windowInsetsController?.apply {
        systemBarsBehavior = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            android.view.WindowInsetsController.BEHAVIOR_DEFAULT
        } else {
            // API 30 uses value 1 for swipe behavior, renamed DEFAULT in API 31.
            1
        }
        show(android.view.WindowInsets.Type.systemBars())
    }
}

internal fun showLegacyMenuSystemBars(view: android.view.View, window: android.view.Window) {
    WindowCompat.getInsetsController(window, view).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        show(WindowInsetsCompat.Type.systemBars())
    }
}

@Composable
private fun BoxScope.StreamingControlsMenu(
    streamingEngine: StreamingEngine,
    navController: NavController,
    topButtonMaxWidth: Dp,
    controlsExpanded: Boolean,
    onControlsExpandedChange: (Boolean) -> Unit,
    studioMode: Boolean,
    onRecord: () -> Unit,
    onScreenCapture: () -> Unit,
    onVideoPicker: () -> Unit,
    onEditScene: () -> Unit,
    audioChainState: AudioChainState,
    onSelectAudioPreset: (String) -> Unit,
) {
    var presetDialogOpen by remember { mutableStateOf(false) }
    fun dismissControls() { onControlsExpandedChange(false) }
    Box(
        modifier = Modifier.align(Alignment.TopStart).padding(top = VividSpacing.x3, start = VividSpacing.x4),
    ) {
        Button(
            onClick = { onControlsExpandedChange(true) },
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
            modifier = Modifier.widthIn(max = topButtonMaxWidth).testTag("open_controls"),
            contentPadding = PaddingValues(horizontal = VividSpacing.x3),
        ) {
            Text(stringResource(R.string.streaming_controls), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(
            expanded = controlsExpanded,
            onDismissRequest = { onControlsExpandedChange(false) },
            modifier = Modifier.width(adaptiveControlsMaxWidth(LocalWindowWidthClass.current)).testTag("controls_menu"),
        ) {
            MenuSystemBarsEffect()
            SourceSelectionItems(streamingEngine, ::dismissControls, onScreenCapture, onVideoPicker)
            AudioPresetMenuItem(audioChainState) {
                dismissControls()
                presetDialogOpen = true
            }
            if (studioMode) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.scene_editor_open)) },
                    onClick = {
                        dismissControls()
                        onEditScene()
                    },
                )
                RecordingMenuItem(streamingEngine, onRecord)
                CameraToggleItems(streamingEngine, navController, ::dismissControls)
                VideoEffectItems(streamingEngine)
                ExposureMenuItems(streamingEngine)
            }
            ControlsNavigationItems(
                navController,
                ::dismissControls,
                includeReplayLibrary = studioMode,
            )
        }
        if (presetDialogOpen) {
            val audioBusState by streamingEngine.audioBusState.collectAsStateWithLifecycle(
                com.vivid.core.data.AudioBusMixState(),
            )
            AudioPresetDialog(
                state = audioChainState,
                busState = audioBusState,
                onDismiss = { presetDialogOpen = false },
                onSelect = { key ->
                    presetDialogOpen = false
                    onSelectAudioPreset(key)
                },
            )
        }
    }
}

@Composable
private fun AudioPresetMenuItem(state: AudioChainState, onClick: () -> Unit) {
    val document = state.document
    val label = when (val preset = AudioChainPresetId.fromKey(document.presetId)) {
        null -> document.userPresets.firstOrNull { "user:${it.id}" == document.presetId || it.id == document.presetId }?.name
            ?: stringResource(R.string.streaming_audio_preset_custom)
        else -> stringResource(audioPresetLabelRes(preset))
    }
    DropdownMenuItem(
        text = { Text(stringResource(R.string.streaming_audio_preset_current, label)) },
        onClick = onClick,
        modifier = Modifier.testTag("audio_preset_menu"),
    )
}

@Composable
private fun AudioPresetDialog(
    state: AudioChainState,
    busState: com.vivid.core.data.AudioBusMixState = com.vivid.core.data.AudioBusMixState(),
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val document = state.document
    val selectedDescription = stringResource(R.string.streaming_audio_preset_selected)
    val limiterSuffix = stringResource(R.string.streaming_audio_bus_limiter_suffix)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.streaming_audio_presets)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(VividSpacing.x1),
            ) {
                AudioChainPresetId.entries.forEach { preset ->
                    val selected = document.presetId == preset.key
                    TextButton(
                        onClick = { onSelect(preset.key) },
                        enabled = state.writable,
                        modifier = Modifier.fillMaxWidth().testTag("audio_preset_${preset.key}"),
                    ) {
                        if (selected) {
                            Icon(Icons.Filled.Check, contentDescription = selectedDescription)
                            Spacer(Modifier.width(VividSpacing.x1))
                        }
                        Text(stringResource(audioPresetLabelRes(preset)))
                    }
                }
                document.userPresets.forEach { userPreset ->
                    val key = "user:${userPreset.id}"
                    val selected = document.presetId == key
                    TextButton(
                        onClick = { onSelect(key) },
                        enabled = state.writable,
                        modifier = Modifier.fillMaxWidth().testTag("audio_preset_${userPreset.id}"),
                    ) {
                        if (selected) {
                            Icon(Icons.Filled.Check, contentDescription = selectedDescription)
                            Spacer(Modifier.width(VividSpacing.x1))
                        }
                        Text(userPreset.name)
                    }
                }
                Text(
                    text = stringResource(R.string.streaming_audio_buses_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                com.vivid.core.data.AudioBus.entries.forEach { bus ->
                    val meter = busState.meter(bus)
                    val name = stringResource(
                        when (bus) {
                            com.vivid.core.data.AudioBus.MICROPHONE -> R.string.streaming_audio_bus_mic
                            com.vivid.core.data.AudioBus.MEDIA -> R.string.streaming_audio_bus_media
                            com.vivid.core.data.AudioBus.CUES -> R.string.streaming_audio_bus_cues
                        },
                    )
                    Text(
                        text = stringResource(
                            R.string.streaming_audio_bus_line,
                            name,
                            meter.levelDbfs.roundToInt().coerceIn(-120, 0),
                            if (meter.limiterActive) limiterSuffix else "",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("streaming_audio_bus_diag_${bus.name}"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.streaming_audio_preset_close))
            }
        },
    )
}

@StringRes
private fun audioPresetLabelRes(preset: AudioChainPresetId): Int = when (preset) {
    AudioChainPresetId.OFF -> R.string.streaming_audio_preset_off
    AudioChainPresetId.QUIET_ROOM -> R.string.streaming_audio_preset_quiet_room
    AudioChainPresetId.OUTDOORS_WIND -> R.string.streaming_audio_preset_outdoors_wind
    AudioChainPresetId.LOUD_CROWD -> R.string.streaming_audio_preset_loud_crowd
    AudioChainPresetId.CUSTOM -> R.string.streaming_audio_preset_custom
}

@StringRes
private fun bypassLabelRes(reason: MicBypassReason): Int = when (reason) {
    MicBypassReason.CHAIN_DISABLED -> R.string.streaming_mic_bypass_chain_disabled
    MicBypassReason.NON_MIC_INPUT -> R.string.streaming_mic_bypass_non_mic
    MicBypassReason.UNSUPPORTED_SCHEMA -> R.string.streaming_mic_bypass_unsupported_schema
    MicBypassReason.PROCESSING_ERROR -> R.string.streaming_mic_bypass_error
    MicBypassReason.LEGACY_PATH -> R.string.streaming_mic_bypass_legacy
}

@Composable
private fun MicAudioControls(
    state: MicAudioState,
    document: com.vivid.core.data.AudioChainDocument,
    onMutedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bypassReason = state.bypassReason
    val status = when {
        state.muted -> stringResource(R.string.streaming_mic_muted)
        bypassReason != null -> stringResource(bypassLabelRes(bypassReason))
        !document.parameters.gate.enabled -> stringResource(R.string.streaming_mic_gate_off)
        state.gateOpen -> stringResource(R.string.streaming_mic_gate_open)
        else -> stringResource(R.string.streaming_mic_gate_closed)
    }
    val level = state.levelDbfs.roundToInt().coerceIn(-120, 0)
    val meterFraction = ((state.levelDbfs + 60f) / 60f).coerceIn(0f, 1f)
    val meterDescription = stringResource(R.string.streaming_mic_meter_desc, level, status)
    val mutedState = stringResource(R.string.streaming_mic_muted)
    val liveState = stringResource(R.string.streaming_mic_live)
    val muteDescription = stringResource(R.string.streaming_mic_mute)
    val unmuteDescription = stringResource(R.string.streaming_mic_unmute)
    Surface(
        modifier = modifier.testTag("mic_audio_controls"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = VividSpacing.x2, vertical = VividSpacing.x1),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
        ) {
            Box(modifier = Modifier.size(VividSizes.touchTargetMin), contentAlignment = Alignment.Center) {
                IconToggleButton(
                    checked = state.muted,
                    onCheckedChange = onMutedChange,
                    modifier = Modifier
                        .size(VividSizes.touchTargetMin)
                        .testTag("mic_mute_toggle")
                        .semantics {
                            role = Role.Switch
                            stateDescription = if (state.muted) mutedState else liveState
                        },
                ) {
                    Icon(
                        imageVector = if (state.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                        contentDescription = if (state.muted) unmuteDescription else muteDescription,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(8.dp)
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                                MaterialTheme.shapes.small,
                            )
                            .testTag("mic_level_meter")
                            .semantics {
                                contentDescription = meterDescription
                                progressBarRangeInfo = ProgressBarRangeInfo(meterFraction, 0f..1f)
                            },
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(meterFraction)
                                .height(8.dp)
                                .background(
                                    if (state.muted) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    MaterialTheme.shapes.small,
                                ),
                        )
                    }
                    Text(
                        text = stringResource(R.string.streaming_mic_level_value, level),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SourceSelectionItems(streamingEngine: StreamingEngine, onDismiss: () -> Unit, onScreenCapture: () -> Unit, onVideoPicker: () -> Unit) {
    val activeSourceKind by streamingEngine.activeSourceKind.collectAsStateWithLifecycle()
    val uvcDevices by streamingEngine.uvcVideoDevices.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingUvcDeviceName by rememberSaveable { mutableStateOf<String?>(null) }
    val uvcPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val requestedName = pendingUvcDeviceName
        pendingUvcDeviceName = null
        val grantedName = result.data?.getStringExtra(SceneUsbPermissionActivity.EXTRA_DEVICE_NAME)
        if (result.resultCode == Activity.RESULT_OK && requestedName != null && grantedName == requestedName) {
            streamingEngine.refreshUvcVideoDevices()
            val granted = streamingEngine.uvcVideoDevices.value
                .firstOrNull { it.deviceName == requestedName }?.permissionGranted == true
            if (granted) streamingEngine.switchSource(VideoSourceKind.UVC)
        }
    }
    LaunchedEffect(Unit) { streamingEngine.refreshUvcVideoDevices() }
    DropdownMenuItem(
        onClick = {
            onDismiss()
            streamingEngine.switchSource(VideoSourceKind.CAMERA)
        },
        enabled = activeSourceKind != VideoSourceKind.CAMERA,
        text = {
            Text(stringResource(R.string.streaming_source_camera))
        },
    )
    DropdownMenuItem(
        onClick = {
            onDismiss()
            onScreenCapture()
        },
        enabled = activeSourceKind != VideoSourceKind.SCREEN_CAPTURE,
        text = {
            Text(stringResource(R.string.streaming_source_screen))
        },
    )
    DropdownMenuItem(
        onClick = {
            onDismiss()
            onVideoPicker()
        },
        enabled = activeSourceKind != VideoSourceKind.VIDEO_PLAYER,
        text = {
            Text(stringResource(R.string.streaming_source_video))
        },
    )
    uvcDevices.firstOrNull()?.let { device ->
        DropdownMenuItem(
            onClick = {
                onDismiss()
                if (device.permissionGranted) {
                    streamingEngine.switchSource(VideoSourceKind.UVC)
                } else if (pendingUvcDeviceName == null) {
                    pendingUvcDeviceName = device.deviceName
                    uvcPermission.launch(
                        Intent(context, SceneUsbPermissionActivity::class.java)
                            .putExtra(SceneUsbPermissionActivity.EXTRA_DEVICE_NAME, device.deviceName),
                    )
                }
            },
            enabled = activeSourceKind != VideoSourceKind.UVC,
            text = {
                Text(stringResource(R.string.streaming_source_uvc))
            },
        )
    }
}

@Composable
private fun RecordingMenuItem(streamingEngine: StreamingEngine, onRecord: () -> Unit) {
    val activeSourceKind by streamingEngine.activeSourceKind.collectAsStateWithLifecycle()
    val replayState by streamingEngine.replayState.collectAsStateWithLifecycle()
    val composition by streamingEngine.sceneComposition.collectAsStateWithLifecycle()
    val streamingState by streamingEngine.streamingState.collectAsStateWithLifecycle()
    val canRecord = remember(activeSourceKind, composition, streamingState, replayState) {
        streamingEngine.canRecordReplay()
    }
    DropdownMenuItem(
        modifier = Modifier.testTag("replay_record"),
        enabled = replayState is ReplayState.Recording || canRecord,
        onClick = {
            if (replayState is ReplayState.Recording) {
                streamingEngine.stopReplay()
            } else {
                onRecord()
            }
        },
        leadingIcon = {
            Icon(
                Icons.Filled.FiberManualRecord,
                contentDescription = null,
                tint = if (replayState is ReplayState.Recording) {
                    MaterialTheme.colorScheme.error
                } else {
                    LocalContentColor.current
                },
            )
        },
        text = {
            Text(
                stringResource(
                    if (replayState is ReplayState.Recording) {
                        R.string.streaming_replay_stop
                    } else {
                        R.string.streaming_replay_record
                    },
                ),
            )
        },
    )
}

@Composable
private fun CameraToggleItems(streamingEngine: StreamingEngine, navController: NavController, onDismiss: () -> Unit) {
    val activeSourceKind by streamingEngine.activeSourceKind.collectAsStateWithLifecycle()
    val torchEnabled by streamingEngine.torchEnabled.collectAsStateWithLifecycle()
    val stabilizationEnabled by streamingEngine.stabilizationEnabled.collectAsStateWithLifecycle()
    val focusMode by streamingEngine.focusMode.collectAsStateWithLifecycle()
    val camOn = stringResource(R.string.streaming_a11y_state_on)
    val camOff = stringResource(R.string.streaming_a11y_state_off)
    DropdownMenuItem(
        onClick = { streamingEngine.toggleTorch() },
        enabled = activeSourceKind == VideoSourceKind.CAMERA,
        modifier = Modifier.semantics {
            role = Role.Switch
            stateDescription = if (torchEnabled) camOn else camOff
        },
        text = {
            Text(
                stringResource(
                    if (torchEnabled) R.string.streaming_torch_on else R.string.streaming_torch_off,
                ),
            )
        },
    )
    DropdownMenuItem(
        onClick = { streamingEngine.toggleStabilization() },
        enabled = activeSourceKind == VideoSourceKind.CAMERA,
        modifier = Modifier.semantics {
            role = Role.Switch
            stateDescription = if (stabilizationEnabled) camOn else camOff
        },
        text = {
            Text(
                stringResource(
                    if (stabilizationEnabled) R.string.streaming_stabilization_on else R.string.streaming_stabilization_off,
                ),
            )
        },
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.streaming_obs_content_desc)) },
        leadingIcon = { Icon(Icons.Default.Podcasts, contentDescription = null) },
        onClick = {
            onDismiss()
            navController.navigate("obs_control")
        },
    )
    DropdownMenuItem(
        onClick = { streamingEngine.toggleFocusLock() },
        enabled = activeSourceKind == VideoSourceKind.CAMERA,
        modifier = Modifier.semantics {
            role = Role.Switch
            stateDescription = if (focusMode == FocusMode.LOCKED_INFINITY) camOn else camOff
        },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val isLocked = focusMode == FocusMode.LOCKED_INFINITY
                Icon(
                    imageVector = if (isLocked) Icons.Filled.Lock else Icons.Filled.LockOpen,
                    contentDescription = null,
                    modifier = Modifier.size(VividSizes.iconSm),
                )
                Spacer(Modifier.width(VividSpacing.x15))
                Text(
                    stringResource(
                        if (isLocked) R.string.streaming_focus_inf else R.string.streaming_focus_auto,
                    ),
                )
            }
        },
    )
}

@Composable
private fun VideoEffectItems(streamingEngine: StreamingEngine) {
    val camOn = stringResource(R.string.streaming_a11y_state_on)
    val camOff = stringResource(R.string.streaming_a11y_state_off)
    val activeFilter by streamingEngine.activeFilter.collectAsStateWithLifecycle()
    val lowLightBoostEnabled by streamingEngine.lowLightBoostEnabled.collectAsStateWithLifecycle()
    val activeLutPreset by streamingEngine.activeLutPreset.collectAsStateWithLifecycle()
    val activeColorSpace by streamingEngine.activeColorSpace.collectAsStateWithLifecycle()
    DropdownMenuItem(
        onClick = { streamingEngine.nextVideoFilter() },
        text = {
            Text(
                stringResource(
                    R.string.streaming_filter_label,
                    stringResource(activeFilter.labelRes),
                ),
            )
        },
    )
    DropdownMenuItem(
        onClick = { streamingEngine.toggleLowLightBoost() },
        modifier = Modifier.semantics {
            role = Role.Switch
            stateDescription = if (lowLightBoostEnabled) camOn else camOff
        },
        text = {
            Text(
                stringResource(
                    if (lowLightBoostEnabled) R.string.streaming_boost_on else R.string.streaming_boost_off,
                ),
            )
        },
    )
    DropdownMenuItem(
        onClick = {
            val nextPreset = when (activeLutPreset) {
                com.vivid.feature.streaming.LutPreset.NONE -> com.vivid.feature.streaming.LutPreset.WARM
                com.vivid.feature.streaming.LutPreset.WARM -> com.vivid.feature.streaming.LutPreset.COOL
                com.vivid.feature.streaming.LutPreset.COOL -> com.vivid.feature.streaming.LutPreset.NONE
            }
            streamingEngine.setLutPreset(nextPreset)
        },
        text = {
            Text(
                stringResource(
                    when (activeLutPreset) {
                        com.vivid.feature.streaming.LutPreset.NONE -> R.string.streaming_lut_none
                        com.vivid.feature.streaming.LutPreset.WARM -> R.string.streaming_lut_warm
                        com.vivid.feature.streaming.LutPreset.COOL -> R.string.streaming_lut_cool
                    },
                ),
            )
        },
    )
    DropdownMenuItem(
        onClick = {
            val nextSpace = when (activeColorSpace) {
                com.vivid.feature.streaming.ColorSpace.SRGB -> com.vivid.feature.streaming.ColorSpace.DISPLAY_P3
                com.vivid.feature.streaming.ColorSpace.DISPLAY_P3 -> com.vivid.feature.streaming.ColorSpace.APPLE_LOG
                com.vivid.feature.streaming.ColorSpace.APPLE_LOG -> com.vivid.feature.streaming.ColorSpace.SRGB
            }
            streamingEngine.setColorSpace(nextSpace)
        },
        text = {
            Text(
                stringResource(
                    R.string.streaming_color_space_label,
                    stringResource(activeColorSpace.labelRes),
                ),
            )
        },
    )
}

@Composable
private fun ExposureMenuItems(streamingEngine: StreamingEngine) {
    val activeSourceKind by streamingEngine.activeSourceKind.collectAsStateWithLifecycle()
    val exposure by streamingEngine.exposure.collectAsStateWithLifecycle()
    val exposureRange by streamingEngine.exposureRange.collectAsStateWithLifecycle()
    val autoExposureEnabled by streamingEngine.autoExposureEnabled.collectAsStateWithLifecycle()
    val autoWhiteBalanceEnabled by streamingEngine.autoWhiteBalanceEnabled.collectAsStateWithLifecycle()
    val hasWhiteBalance = streamingEngine.hasWhiteBalanceControl()
    if (exposureRange != null || hasWhiteBalance) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("camera_controls_panel"),
            verticalArrangement = Arrangement.spacedBy(VividSpacing.x1),
        ) {
            // A11y: Zustandstexte für die Auto-Toggles (TalkBack).
            val autoOn = stringResource(R.string.streaming_a11y_state_on)
            val autoOff = stringResource(R.string.streaming_a11y_state_off)
            exposureRange?.let { range ->
                // A11y: aktueller EV-Wert als Zustand des Sliders.
                val exposureState = stringResource(R.string.streaming_exposure_label, exposure)
                Row(
                    modifier = Modifier.padding(horizontal = VividSpacing.x4),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.streaming_exposure_label, exposure),
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Spacer(Modifier.width(VividSpacing.x2))
                    Slider(
                        value = exposure.toFloat(),
                        onValueChange = { streamingEngine.setExposure(it.toInt()) },
                        valueRange = range.first.toFloat()..range.last.toFloat(),
                        steps = (range.last - range.first - 1).coerceAtLeast(0),
                        enabled = activeSourceKind == VideoSourceKind.CAMERA && autoExposureEnabled,
                        modifier = Modifier
                            .weight(1f)
                            .semantics {
                                stateDescription = exposureState
                            },
                    )
                }
                DropdownMenuItem(
                    onClick = { streamingEngine.setAutoExposure(!autoExposureEnabled) },
                    enabled = activeSourceKind == VideoSourceKind.CAMERA,
                    modifier = Modifier.semantics {
                        role = Role.Switch
                        stateDescription = if (autoExposureEnabled) autoOn else autoOff
                    },
                    text = {
                        Text(
                            stringResource(
                                if (autoExposureEnabled) R.string.streaming_auto_exposure_on else R.string.streaming_auto_exposure_off,
                            ),
                        )
                    },
                )
            }
            if (hasWhiteBalance) {
                DropdownMenuItem(
                    onClick = { streamingEngine.setAutoWhiteBalance(!autoWhiteBalanceEnabled) },
                    enabled = activeSourceKind == VideoSourceKind.CAMERA,
                    modifier = Modifier.semantics {
                        role = Role.Switch
                        stateDescription = if (autoWhiteBalanceEnabled) autoOn else autoOff
                    },
                    text = {
                        Text(
                            stringResource(
                                if (autoWhiteBalanceEnabled) R.string.streaming_auto_wb_on else R.string.streaming_auto_wb_off,
                            ),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun ControlsNavigationItems(
    navController: NavController,
    onDismiss: () -> Unit,
    includeReplayLibrary: Boolean,
) {
    HorizontalDivider()
    if (includeReplayLibrary) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.replay_library_title)) },
            onClick = {
                onDismiss()
                navController.navigate("replay_library")
            },
        )
    }
    DropdownMenuItem(
        text = { Text(stringResource(R.string.streaming_help_content_desc)) },
        onClick = {
            onDismiss()
            navController.navigate("help_route")
        },
    )
}

@Composable
private fun StreamStartButton(streamingState: StreamingState, onStop: () -> Unit, onStart: () -> Unit) {
    var confirmStop by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(streamingState) {
        if (streamingState !is StreamingState.Streaming) confirmStop = false
    }
    if (confirmStop && streamingState is StreamingState.Streaming) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(stringResource(R.string.streaming_stop_confirm_title)) },
            text = { Text(stringResource(R.string.streaming_stop_confirm_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmStop = false
                        onStop()
                    },
                    modifier = Modifier.testTag("confirm_stop_stream"),
                ) { Text(stringResource(R.string.streaming_stop_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStop = false }) {
                    Text(stringResource(R.string.streaming_keep_live))
                }
            },
        )
    }
    Button(
        onClick = {
            when (streamingState) {
                // Nichts ist live: ein Start in Vorbereitung wird ohne Rueckfrage
                // abgebrochen (der Dialog spricht von einer laufenden Uebertragung).
                is StreamingState.Preparing -> onStop()
                is StreamingState.Streaming -> confirmStop = true
                else -> onStart()
            }
        },
        modifier = Modifier.testTag("stream_start_stop"),
    ) {
        val buttonText = when (streamingState) {
            is StreamingState.Idle -> stringResource(R.string.streaming_start)
            is StreamingState.Preparing -> stringResource(R.string.streaming_cancel_start)
            is StreamingState.Streaming -> stringResource(R.string.streaming_stop)
            is StreamingState.Failed -> stringResource(R.string.streaming_retry)
        }
        Text(buttonText)
    }
}

/**
 * Vor-Go-Live-Panel (#484): zeigt die Befunde des Selbst-Checks und die
 * Encoder-Modus-Zeile dauerhaft an, bis es geschlossen wird. Scrollbar und
 * hoehenbegrenzt, damit es auch bei 200 % Systemschrift nicht ueber die
 * Startleiste laeuft.
 */
@Composable
internal fun StreamPreflightPanel(
    findings: List<PreflightFinding>,
    canStartAnyway: Boolean,
    onStartAnyway: () -> Unit,
    onFix: (PreflightFix) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasError = findings.any { it.isError }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = OverlayMaxWidth)
                .heightIn(max = maxHeight)
                .testTag("stream_preflight_panel"),
            shape = MaterialTheme.shapes.medium,
            color = if (hasError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            contentColor = if (hasError) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(start = VividSpacing.x4, end = VividSpacing.x2, top = VividSpacing.x2, bottom = VividSpacing.x3),
                verticalArrangement = Arrangement.spacedBy(VividSpacing.x2),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.streaming_preflight_title),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    VividIconButton(
                        icon = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.streaming_preflight_dismiss),
                        onClick = onDismiss,
                        modifier = Modifier.testTag("stream_preflight_dismiss"),
                    )
                }
                if (hasError) {
                    Text(
                        text = stringResource(R.string.streaming_preflight_blocked),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                // Die Aktion steht vor der Liste, damit sie auch bei 200 %
                // Systemschrift ohne Scrollen erreichbar bleibt.
                if (canStartAnyway) {
                    TextButton(
                        onClick = onStartAnyway,
                        modifier = Modifier
                            .align(Alignment.End)
                            .testTag("stream_preflight_start_anyway"),
                    ) {
                        Text(stringResource(R.string.streaming_preflight_start_anyway))
                    }
                }
                findings.forEach { finding ->
                    Column(Modifier.testTag("stream_preflight_issue")) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(VividSpacing.x2),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                imageVector = when {
                                    finding.isError -> Icons.Filled.ErrorOutline
                                    finding.isWarning -> Icons.Filled.WarningAmber
                                    else -> Icons.Filled.CheckCircle
                                },
                                contentDescription = null,
                                modifier = Modifier.size(VividSizes.iconSm),
                            )
                            Text(
                                text = resolveFindingText(finding),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        // Jeder Befund nennt den Screen, der ihn behebt (#484).
                        finding.fix?.let { fix ->
                            TextButton(
                                onClick = { onFix(fix) },
                                modifier = Modifier.testTag("stream_preflight_fix"),
                                contentPadding = PaddingValues(horizontal = VividSpacing.x2),
                            ) {
                                Text(
                                    text = stringResource(fix.labelRes),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal data class PreviewNotice(
    val text: String,
    val isError: Boolean,
    val source: String,
    val sequence: Int,
    val persistent: Boolean = false,
)

/** Local, bounded feedback: it cannot cover the top buttons or the bottom selectors. */
@Composable
internal fun TransientPreviewMessage(notice: PreviewNotice, onDismiss: () -> Unit) {
    val dismiss by rememberUpdatedState(onDismiss)
    if (!notice.persistent) {
        LaunchedEffect(notice) {
            kotlinx.coroutines.delay(3_000)
            dismiss()
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = VividSpacing.x4)) {
        Surface(
            onClick = onDismiss,
            modifier = Modifier.align(Alignment.Center).widthIn(max = OverlayMaxWidth).heightIn(max = maxHeight)
                .testTag("stream_preview_message"),
            shape = MaterialTheme.shapes.medium,
            color = if (notice.isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = if (notice.isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
        ) {
            Text(
                notice.text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = VividSpacing.x4, vertical = VividSpacing.x25),
            )
        }
    }
}

@Composable
private fun rememberDisplayRotation(): Int {
    val context = LocalContext.current
    val localView = LocalView.current
    var displayRotationDegrees by remember { mutableIntStateOf((localView.display?.rotation ?: Surface.ROTATION_0) * 90) }
    DisposableEffect(context, localView) {
        val manager = context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == localView.display?.displayId) {
                    displayRotationDegrees = (localView.display?.rotation ?: Surface.ROTATION_0) * 90
                }
            }
        }
        manager?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { manager?.unregisterDisplayListener(listener) }
    }
    return displayRotationDegrees
}

@Composable
private fun rememberRecordingAction(viewModel: StreamingViewModel, onError: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val recordingErrorMessage = stringResource(R.string.streaming_replay_start_error)
    val latestOnError by rememberUpdatedState(onError)
    fun startRecording() {
        viewModel.toggleReplay { if (!it) latestOnError(recordingErrorMessage) }
    }
    val recordingPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants.values.all { it }) startRecording() else latestOnError(recordingErrorMessage)
    }
    fun requestPermissionsAndRecord() {
        val missing = buildList {
            if (viewModel.streamingEngine.sceneNeedsCameraPermission()) add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
        }.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startRecording() else recordingPermissionLauncher.launch(missing.toTypedArray())
    }

    return ::requestPermissionsAndRecord
}

@Composable
private fun rememberStreamStartAction(
    viewModel: StreamingViewModel,
    streamingEngine: StreamingEngine,
    onPermissionsChanged: (Boolean) -> Unit,
): () -> Unit {
    val context = LocalContext.current

    // #326: Der MediaProjection-Consent ist ab Android 14 ein einmaliges Token.
    // Für die aktive Screen-Capture-Quelle wird der System-Dialog deshalb vor
    // jedem Go-Live neu gezeigt — sonst startet der Stream mit toter Projektion
    // und der Service stirbt als "Unable to start service" (#327).
    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (streamingEngine.onScreenCaptureConsentResult(result.resultCode, result.data)) {
            viewModel.startStream()
        }
        // Abgelehnt/abgebrochen: kein Start ohne gültigen Consent. Die Quelle
        // bleibt aktiv, damit der nächste Versuch den Dialog erneut zeigt.
    }

    fun startStreamWithFreshConsent() {
        if (!streamingEngine.needsScreenCaptureConsent()) {
            viewModel.startStream()
            return
        }
        val consentIntent = streamingEngine.createScreenCaptureConsentIntent()
        if (consentIntent == null) {
            // Quelle (noch) nicht erzeugt — der Start scheitert kontrolliert
            // über den Engine-Zustand statt über eine tote Projektion.
            viewModel.startStream()
        } else {
            consentLauncher.launch(consentIntent)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants.values.all { it }) {
            onPermissionsChanged(true)
            startStreamWithFreshConsent()
        } else {
            onPermissionsChanged(false)
        }
    }

    fun requestPermissionsAndStart() {
        val needed = buildList {
            if (streamingEngine.sceneNeedsCameraPermission()) add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            onPermissionsChanged(true)
            startStreamWithFreshConsent()
        } else {
            onPermissionsChanged(false)
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    return ::requestPermissionsAndStart
}

@Composable
private fun StreamSessionFeedback(
    cameraStatus: CameraModeStatus,
    targets: List<StreamTargetState>,
    state: StreamingState,
    startAttempt: Int,
    onMessage: (String, Boolean, Boolean) -> Unit,
) {
    val cameraMessage = cameraStatus.notice?.let { notice ->
        stringResource(
            when (notice) {
                CameraModeNotice.UNSUPPORTED -> R.string.camera_mode_fallback_unsupported
                CameraModeNotice.PREPARATION_FAILED -> R.string.camera_mode_fallback_preparation
                CameraModeNotice.CAPTURE_FAILED -> R.string.camera_mode_capture_failed
                CameraModeNotice.RECORDING_FAILED -> R.string.camera_mode_recording_failed
                CameraModeNotice.DEVICE_FALLBACK -> R.string.camera_device_fallback
                CameraModeNotice.DEVICE_FAILED -> R.string.camera_device_failed
            },
        )
    }
    LaunchedEffect(cameraMessage) { cameraMessage?.let { onMessage(it, false, false) } }
    val failedTarget = targets.firstOrNull { it.status == StreamTargetStatus.FAILED }
    val failure = when {
        state is StreamingState.Failed ->
            state.reasonRes
                ?.let { stringResource(it) }
                ?: state.reason.orEmpty()
        state is StreamingState.Streaming && failedTarget != null -> failedTarget.failureReason.orEmpty()
        else -> null
    }
    // Own failure causes stay visible until retry or dismissal; raw library text expires.
    val persistent = state is StreamingState.Failed && state.reasonRes != null
    val failureMessage = failure?.let { stringResource(R.string.streaming_error_prefix, it) }
    LaunchedEffect(failureMessage, startAttempt, persistent) {
        failureMessage?.let { onMessage(it, true, persistent) }
    }
}

@Composable
private fun RefreshTwitchStatus(streamingState: StreamingState, twitchViewModel: TwitchChannelViewModel) {
    // Viewerzahl während eines laufenden Twitch-Streams periodisch aktualisieren.
    LaunchedEffect(streamingState is StreamingState.Streaming) {
        if (streamingState is StreamingState.Streaming) {
            while (true) {
                twitchViewModel.refresh()
                kotlinx.coroutines.delay(TWITCH_REFRESH_INTERVAL_MS)
            }
        }
    }
}

@Composable
private fun rememberSceneSelectionAction(
    viewModel: StreamingViewModel,
    scenes: List<com.vivid.core.data.StreamScene>,
): (com.vivid.core.data.StreamScene) -> Unit {
    val engine = viewModel.streamingEngine
    val latestScenes by rememberUpdatedState(scenes)
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    var previousSource by rememberSaveable { mutableStateOf(VideoSourceKind.CAMERA.name) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val scene = latestScenes.find {
            it.id == pendingId && it.enabled &&
                it.videoSource == com.vivid.core.data.SceneVideoSource.SCREEN_CAPTURE
        }
        pendingId = null
        val granted = engine.onScreenCaptureConsentResult(result.resultCode, result.data)
        if (granted && scene != null) {
            viewModel.applyScene(scene)
        } else {
            engine.switchSource(VideoSourceKind.valueOf(previousSource))
        }
    }
    return { scene ->
        if (scene.videoSource == com.vivid.core.data.SceneVideoSource.SCREEN_CAPTURE) {
            previousSource = engine.activeSourceKind.value.name
            if (engine.switchSource(VideoSourceKind.SCREEN_CAPTURE)) {
                val intent = engine.createScreenCaptureConsentIntent()
                if (intent != null) {
                    pendingId = scene.id
                    launcher.launch(intent)
                } else {
                    engine.switchSource(VideoSourceKind.valueOf(previousSource))
                }
            }
        } else {
            viewModel.applyScene(scene)
        }
    }
}

@Composable
private fun rememberScreenCaptureAction(viewModel: StreamingViewModel): () -> Unit {
    // S2: Screen-Capture (MediaProjection) — Consent-Dialog und Quellen-Wechsel.
    // Scene-Projektionen laufen ueber den FGS; die Legacy-Quelle behandelt das
    // Ergebnis weiterhin direkt in der Engine.
    val streamingEngine = viewModel.streamingEngine
    var pendingSceneSourceId by rememberSaveable { mutableStateOf<String?>(null) }
    val screenCaptureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val sceneSourceId = pendingSceneSourceId
        pendingSceneSourceId = null
        val granted = if (sceneSourceId != null) {
            result.data?.let { viewModel.grantSceneProjection(sceneSourceId, result.resultCode, it) } == true
        } else {
            streamingEngine.onScreenCaptureConsentResult(result.resultCode, result.data)
        }
        if (!granted) {
            // Consent verweigert → zurück zur Kamera; die Quelle bleibt für einen
            // erneuten Versuch erzeugt (Consent wird beim nächsten Toggle neu angefragt).
            streamingEngine.switchSource(VideoSourceKind.CAMERA)
        }
    }

    fun requestScreenCapture() {
        if (streamingEngine.switchSource(VideoSourceKind.SCREEN_CAPTURE)) {
            streamingEngine.createScreenCaptureConsentIntent()?.let {
                pendingSceneSourceId = streamingEngine.takeSceneProjectionConsentSourceId()
                screenCaptureLauncher.launch(it)
            }
        }
    }

    return ::requestScreenCapture
}

@Composable
private fun rememberVideoPickerAction(streamingEngine: StreamingEngine): () -> Unit {
    // S3: Video-Player (Datei) — der SAF-Picker liefert die Content-Uri, die an
    // die Video-Player-Quelle der Engine geht. Der Wechsel auf die Quelle passiert
    // erst nach erfolgreicher Auswahl, damit keine leere Quelle aktiv wird.
    val videoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null && streamingEngine.setVideoPlayerUri(uri)) {
            streamingEngine.switchSource(VideoSourceKind.VIDEO_PLAYER)
        }
    }

    return { videoPickerLauncher.launch("video/*") }
}

@Composable
private fun RefreshStreamingScreenOnResume(
    viewModel: StreamingViewModel,
    streamingEngine: StreamingEngine,
    onResume: () -> Unit,
) {
    // Re-validiert die Konfiguration, sobald der Screen wieder sichtbar wird
    // (z. B. nach der Rückkehr aus den Einstellungen).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.runConfigCheck()
                streamingEngine.startIdlePreviewIfReady()
                onResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

/** Permission dialogs are owned by the visible Activity, never by the encoder display. */
@Composable
private fun SceneLocationPermission(viewModel: SceneWidgetsOverlayViewModel = hiltViewModel()) {
    val scene by viewModel.state.collectAsStateWithLifecycle(SceneOverlayState())
    val needsLocation = scene.widgets.any { (_, widget) ->
        widget.type == com.vivid.core.data.WidgetType.TEXT && with(widget.configuration) {
            widgetShowLocation || widgetShowSpeed || widgetShowAltitude ||
                Regex("\\{(lat|lon|location|speed|altitude|road|city|country|distance|gforce)\\}").containsMatchIn(widgetTemplate)
        }
    }
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(needsLocation) {
        if (needsLocation && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            launcher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }
}

private const val TWITCH_REFRESH_INTERVAL_MS = 30_000L

/** Liest den Berechtigungsstand fuer die Preflight-Zeilen (#484). */
private fun readPreflightPermissions(context: Context) = PreflightPermissions(
    camera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED,
    microphone = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED,
    notifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED,
)

/** Löst einen Selbst-Check-Befund in die lokalisierte Meldung auf. */
@Composable
private fun resolveFindingText(finding: PreflightFinding): String {
    val prefix = if (finding.prefixRes != 0) stringResource(finding.prefixRes) else ""
    return prefix + stringResource(finding.messageRes, *finding.formatArgs.toTypedArray())
}
