package com.vivid.irlbroadcaster

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.vivid.BuildConfig
import com.vivid.core.data.AppOrientation
import com.vivid.core.data.AppSettings
import com.vivid.core.data.SettingsRepository
import com.vivid.core.data.ThemeMode
import com.vivid.core.data.UiMode
import com.vivid.core.data.resolveDark
import com.vivid.core.i18n.AppLanguage
import com.vivid.core.startup.CrashLoopGuard
import com.vivid.core.ui.LocalWindowWidthClass
import com.vivid.feature.chat.twitch.TwitchChannelViewModel
import com.vivid.feature.obscontrol.ui.ObsControlScreen
import com.vivid.feature.playback.PlaybackScreen
import com.vivid.feature.settings.ui.AgentControlSettings
import com.vivid.feature.settings.ui.SettingsAboutScreen
import com.vivid.feature.settings.ui.SettingsAppearanceScreen
import com.vivid.feature.settings.ui.SettingsAudioRoute
import com.vivid.feature.settings.ui.SettingsCameraRoute
import com.vivid.feature.settings.ui.SettingsChatBotScreen
import com.vivid.feature.settings.ui.SettingsLocalOverlaysRoute
import com.vivid.feature.settings.ui.SettingsLogsScreen
import com.vivid.feature.settings.ui.SettingsOverlaysScreen
import com.vivid.feature.settings.ui.SettingsRemotePrivacyScreen
import com.vivid.feature.settings.ui.SettingsScreen
import com.vivid.feature.settings.ui.SettingsStreamingObsScreen
import com.vivid.feature.settings.ui.SettingsViewModel
import com.vivid.feature.streaming.ui.ReplayLibraryScreen
import com.vivid.feature.streaming.ui.StreamingScreen
import com.vivid.irlbroadcaster.remote.AgentForeground
import com.vivid.irlbroadcaster.ui.about.AboutScreen
import com.vivid.irlbroadcaster.ui.help.HelpScreen
import com.vivid.irlbroadcaster.ui.theme.VividTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

private const val STREAMING_ROUTE = "streaming_route"
private const val VERSION_NAME_FIELD = "versionName"

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private var previewFullscreen = false
    private val initialCapturePermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { /* ON_RESUME restarts the idle preview after the permission dialog closes. */ }

    internal fun requestInitialCapturePermissions() {
        val preferences = getSharedPreferences("capture_permissions", Context.MODE_PRIVATE)
        if (preferences.getBoolean("initial_request_complete", false)) return
        val missing = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        // Persist before launching: rotation/re-entry must not repeat a denied request.
        preferences.edit { putBoolean("initial_request_complete", true) }
        if (missing.isNotEmpty()) initialCapturePermissions.launch(missing.toTypedArray())
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrapBaseContext(newBase))
    }

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var crashLoopGuard: CrashLoopGuard

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep the preview bright while Vivid is visible; Android releases this
        // automatically when the activity goes into the background.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Draw into the camera cutout too; screens keep controls in safe insets.
        enableEdgeToEdge()
        applySystemBarsVisibility()
        setContent {
            // Darstellung (Settings-Kategorie „Darstellung“): Design-Modus
            // (System/Hell/Dunkel/AMOLED) + Akzentfarbe live anwenden — das
            // Theme reagiert sofort, ohne App-Neustart.
            val savedSettingsState = settingsRepository.appSettingsFlow.collectAsState(initial = null)
            val savedSettings by savedSettingsState
            val uiModeState = remember {
                derivedStateOf { (savedSettingsState.value ?: AppSettings()).uiMode }
            }
            val settings = savedSettings ?: AppSettings()
            val systemDark = isSystemInDarkTheme()
            val dark = settings.themeMode.resolveDark(systemDark)
            // Window Size Class (M3): Einmal pro Activity-Erstellung berechnet
            // - bei Rotation/Faltung wird die Activity neu erstellt und die
            // Klasse korrekt neu abgeleitet. Screens lesen sie ueber die
            // Modul-Naht LocalWindowWidthClass (core-ui).
            //
            // Robustheit statt M3-calculateWindowSizeClass (Startcrash S23/
            // API 34): M3 laesst androidx.window intern die OEM-Vendor-Klassen
            // androidx.window.extensions.* / androidx.window.sidecar.* aufloesen.
            // Fehlen diese auf dem Geraet (z.B. S23/OneUI, API-34-google_apis-
            // Emulator ohne Window-Extensions-Provider), wirft die Aufloesung
            // einen NoClassDefFoundError beim Activity-Start (Startcrash,
            // reproduziert im Emulator-Gate). Try/catch um Composable-Aufrufe
            // verbietet der Compose-Compiler, daher leitet
            // resolveSafeWindowWidthSizeClass die Breite direkt aus der
            // Framework-Metrik ab (ohne Vendor-Provider liefert M3 ohnehin
            // genau das) - identische Schwellen (600/840 dp).
            val viewWidthSizeClass = resolveSafeWindowWidthSizeClass(this@MainActivity)
            CompositionLocalProvider(
                LocalWindowWidthClass provides viewWidthSizeClass,
            ) {
                VividTheme(
                    darkTheme = dark,
                    amoled = settings.themeMode == ThemeMode.AMOLED,
                    accent = settings.themeAccent,
                ) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        VividAppNavigation(
                            uiMode = uiModeState,
                            onPreviewFullscreenChange = ::setPreviewFullscreen,
                            onStreamingScreenChange = { streamingScreen ->
                                applyAppOrientation(savedSettings?.appOrientation, streamingScreen)
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AgentForeground.started(System.identityHashCode(this))
        if (!CrashSafeModeState.active) requestInitialCapturePermissions()
    }

    override fun onStop() {
        AgentForeground.stopped(System.identityHashCode(this))
        super.onStop()
    }

    @Suppress("SourceLockedOrientationActivity")
    internal fun applyAppOrientation(orientation: AppOrientation?, streamingScreen: Boolean) {
        val requested = if (streamingScreen) {
            // Await persisted mode instead of briefly applying the default on restoration.
            when (orientation) {
                AppOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                AppOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                null -> return
            }
        } else {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
        if (requestedOrientation != requested) requestedOrientation = requested
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Reapply the current screen policy after dialogs or another app.
        if (hasFocus) applySystemBarsVisibility()
    }

    private fun setPreviewFullscreen(fullscreen: Boolean) {
        if (previewFullscreen == fullscreen) return
        previewFullscreen = fullscreen
        applySystemBarsVisibility()
    }

    private fun applySystemBarsVisibility() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = if (previewFullscreen) {
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            }
            if (previewFullscreen) {
                hide(WindowInsetsCompat.Type.systemBars())
            } else {
                show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Startup-Safe-Mode (Crash-Schleife): Die Application hat beim
        // Start entschieden, dass dieser Versuch die volle UI nicht
        // versuchen soll - sofort in die Diagnose-Activity weiterleiten.
        // (RESUMED heisst: Die UI WAR erreicht - danach Reset des
        // Crash-Schleifen-Zaehlers, siehe CrashLoopPolicy.onUiReached.)
        if (CrashSafeModeState.active) {
            startActivity(android.content.Intent(this, CrashDiagnosticsActivity::class.java))
            finish()
            return
        }
        crashLoopGuard.markUiReached()
    }
}

/**
 * WindowWidthSizeClass OHNE M3-calculateWindowSizeClass: M3 laesst androidx.window
 * intern die OEM-Vendor-Klassen (`androidx.window.extensions.*` bzw.
 * `androidx.window.sidecar.*`) aufloesen. Fehlen diese auf dem Geraet (z.B.
 * S23/OneUI, API-34-google_apis-Emulator ohne Window-Extensions-Provider), wirft
 * die Aufloesung beim Activity-Start `NoClassDefFoundError` (LinkageError) — die
 * App startete dann auf API 34-Geraeten sofort nicht mehr. Der Compose-Compiler
 * verbietet ausserdem try/catch um Composable-Aufrufe, die M3-Funktion ist also
 * nicht absicherbar — und unnötig: Ohne Vendor-Provider liefert sie ohnehin nur
 * die reine Framework-Metrik (WindowMetricsCalculatorCompat → currentWindowMetrics).
 * Deshalb wird die Breite direkt aus den Framework-Metriken abgeleitet — identische
 * Schwellwerte wie M3 (600/840 dp).
 */
@Suppress("DEPRECATION")
private fun resolveSafeWindowWidthSizeClass(activity: Activity): WindowWidthSizeClass {
    val widthDp = if (Build.VERSION.SDK_INT >= 30) {
        activity.windowManager.currentWindowMetrics.bounds.width() /
            activity.resources.displayMetrics.density
    } else {
        activity.resources.configuration.screenWidthDp.toFloat()
    }
    return when {
        widthDp >= 840f -> WindowWidthSizeClass.Expanded
        widthDp >= 600f -> WindowWidthSizeClass.Medium
        else -> WindowWidthSizeClass.Compact
    }
}

@Composable
fun VividAppNavigation(
    uiMode: State<UiMode>? = null,
    onPreviewFullscreenChange: (Boolean) -> Unit = {},
    onStreamingScreenChange: (Boolean) -> Unit = {},
) {
    val navController = rememberNavController()
    val effectiveUiMode = uiMode ?: remember { mutableStateOf(UiMode.EASY) }
    val currentEntry by navController.currentBackStackEntryAsState()
    var previewRequestsFullscreen by remember { mutableStateOf(true) }
    val previewFullscreen = currentEntry?.destination?.route == STREAMING_ROUTE && previewRequestsFullscreen
    SideEffect {
        onPreviewFullscreenChange(previewFullscreen)
        // Wait for navigation restoration so a settings screen never inherits the stream lock.
        currentEntry?.let { onStreamingScreenChange(it.destination.route == STREAMING_ROUTE) }
    }
    NavHost(navController = navController, startDestination = STREAMING_ROUTE) {
        composable(STREAMING_ROUTE) {
            StreamingScreen(navController = navController, onPreviewFullscreenChange = { previewRequestsFullscreen = it })
        }
        composable("playback/{streamUrl}") { backStackEntry ->
            val streamUrl = backStackEntry.arguments?.getString("streamUrl")
            PlaybackScreen(navController, streamUrl)
        }
        composable("replay_library") {
            ReplayLibraryScreen(navController)
        }
        composable(
            route = "settings_route?versionName={versionName}",
            arguments = listOf(
                navArgument(VERSION_NAME_FIELD) {
                    type = NavType.StringType
                    defaultValue = BuildConfig.VERSION_NAME
                },
            ),
        ) { backStackEntry ->
            SettingsScreen(
                navController = navController,
                installedVersionName = backStackEntry.arguments?.getString(VERSION_NAME_FIELD) ?: BuildConfig.VERSION_NAME,
            )
        }
        composable("settings_streaming") {
            val viewModel: SettingsViewModel = hiltViewModel()
            val twitchViewModel: TwitchChannelViewModel = hiltViewModel()
            val uiState by viewModel.uiState.collectAsState()
            val twitchState by twitchViewModel.uiState.collectAsState()
            SettingsStreamingObsScreen(
                uiState = uiState,
                viewModel = viewModel,
                twitchViewModel = twitchViewModel,
                twitchState = twitchState,
                onBack = { navController.popBackStack() },
            )
        }
        composable("settings_camera") {
            SettingsCameraRoute(onBack = { navController.popBackStack() })
        }
        composable("settings_audio") {
            SettingsAudioRoute(onBack = { navController.popBackStack() })
        }
        composable("settings_appearance") {
            val viewModel: SettingsViewModel = hiltViewModel()
            val uiState by viewModel.uiState.collectAsState()
            SettingsAppearanceScreen(
                uiState = uiState,
                viewModel = viewModel,
                onLocalOverlays = { navController.navigate("settings_local_overlays") },
                onBack = { navController.popBackStack() },
            )
        }
        composable("settings_local_overlays") {
            SettingsLocalOverlaysRoute(onBack = { navController.popBackStack() })
        }
        composable("settings_overlays") {
            SettingsOverlaysScreen(onBack = { navController.popBackStack() })
        }
        composable("settings_chatbot") {
            val viewModel: SettingsViewModel = hiltViewModel()
            val uiState by viewModel.uiState.collectAsState()
            val botUsage by viewModel.botUsage.collectAsState()
            SettingsChatBotScreen(
                uiState = uiState,
                viewModel = viewModel,
                botUsage = botUsage,
                onBack = { navController.popBackStack() },
            )
        }
        composable("settings_logs") {
            SettingsLogsScreen(
                onBack = { navController.popBackStack() },
            )
        }
        composable("settings_remote") {
            val viewModel: SettingsViewModel = hiltViewModel()
            val uiState by viewModel.uiState.collectAsState()
            val remoteControl by viewModel.remoteControl.collectAsState()
            SettingsRemotePrivacyScreen(
                uiState = uiState,
                viewModel = viewModel,
                remoteControl = remoteControl,
                onBack = { navController.popBackStack() },
                agentControls = { AgentControlSettings() },
            )
        }
        composable(
            route = "settings_about?versionName={versionName}",
            arguments = listOf(
                navArgument(VERSION_NAME_FIELD) {
                    type = NavType.StringType
                    defaultValue = BuildConfig.VERSION_NAME
                },
            ),
        ) { backStackEntry ->
            val viewModel: SettingsViewModel = hiltViewModel()
            val updateState by viewModel.updateState.collectAsState()
            SettingsAboutScreen(
                installedVersionName = backStackEntry.arguments?.getString(VERSION_NAME_FIELD)
                    ?: BuildConfig.VERSION_NAME,
                updateState = updateState,
                onOpenAbout = { navController.navigate("about_route") },
                onBack = { navController.popBackStack() },
            )
        }
        composable("obs_control") {
            if (effectiveUiMode.value == UiMode.STUDIO) {
                ObsControlScreen()
            } else {
                LaunchedEffect(Unit) { navController.popBackStack() }
            }
        }
        composable("about_route") {
            AboutScreen(navController = navController)
        }
        composable("help_route") {
            HelpScreen(navController = navController)
        }
    }
}
