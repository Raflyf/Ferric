package dev.livelydesk.ferric

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import dev.livelydesk.ferric.auth.WebLoginActivity
import dev.livelydesk.ferric.auth.WebLoginTarget
import dev.livelydesk.ferric.core.ApkInstallLaunchResult
import dev.livelydesk.ferric.core.ApkInstallStatus
import dev.livelydesk.ferric.core.CoreStateStore
import dev.livelydesk.ferric.core.InAppApkInstaller
import dev.livelydesk.ferric.core.runCatchingCancelSafe
import java.io.File
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import dev.livelydesk.ferric.core.activeDisplayIsPlaying
import dev.livelydesk.ferric.core.activeDisplayTrack
import dev.livelydesk.ferric.core.asStoppedDisplayState
import dev.livelydesk.ferric.core.shouldHandleSearchBackToBrowse
import dev.livelydesk.ferric.core.shouldPreserveSessionOnBack
import dev.livelydesk.ferric.playback.FerricPlaybackService
import dev.livelydesk.ferric.playback.OutputRouteHelper
import dev.livelydesk.ferric.ui.components.AddToPlaylistDialog
import dev.livelydesk.ferric.ui.components.AuroraBackdrop
import dev.livelydesk.ferric.ui.components.FerricCustomPhotoBackdrop
import dev.livelydesk.ferric.ui.components.StreakCelebrationOverlay
import dev.livelydesk.ferric.ui.components.FerricLaunchSplash
import dev.livelydesk.ferric.ui.components.FerricSnackbar
import dev.livelydesk.ferric.ui.components.FerricTab
import dev.livelydesk.ferric.ui.components.FerricUpdateDialogOverlay
import dev.livelydesk.ferric.ui.components.FloatingLiquidGlassDock
import dev.livelydesk.ferric.ui.components.LocalSeasonalLedges
import dev.livelydesk.ferric.ui.components.SeasonalAmbientOverlay
import dev.livelydesk.ferric.ui.components.SeasonalLedgeRegistry
import dev.livelydesk.ferric.ui.screens.AboutSheet
import dev.livelydesk.ferric.ui.screens.AccountsSheet
import dev.livelydesk.ferric.ui.screens.ConnectSheet
import dev.livelydesk.ferric.ui.screens.DetailScreen
import dev.livelydesk.ferric.ui.screens.EqualizerSheet
import dev.livelydesk.ferric.ui.screens.FullPlayerScreen
import dev.livelydesk.ferric.ui.screens.HomeScreen
import dev.livelydesk.ferric.ui.screens.LibraryScreen
import dev.livelydesk.ferric.ui.screens.QueueSheet
import dev.livelydesk.ferric.ui.screens.RecapSheet
import dev.livelydesk.ferric.ui.screens.SearchScreen
import dev.livelydesk.ferric.ui.screens.SettingsSheet
import dev.livelydesk.ferric.ui.screens.ShareCardSheet
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dev.livelydesk.ferric.ui.screens.ShareStudioMode
import dev.livelydesk.ferric.ui.screens.SocialSheet
import dev.livelydesk.ferric.ui.screens.StatsSheet
import dev.livelydesk.ferric.ui.screens.ThemeStudioSheet
import dev.livelydesk.ferric.ui.screens.YouScreen
import dev.livelydesk.ferric.ui.theme.FERRIC_MOTION_MS
import dev.livelydesk.ferric.ui.theme.FERRIC_PAGE_MS
import dev.livelydesk.ferric.ui.theme.FERRIC_SHEET_MS
import dev.livelydesk.ferric.ui.theme.FerricAlertDialog
import dev.livelydesk.ferric.ui.theme.FerricDialogPortalOverlay
import dev.livelydesk.ferric.ui.theme.FerricEaseOut
import dev.livelydesk.ferric.ui.theme.FerricPageEasing
import dev.livelydesk.ferric.ui.theme.FerricSheetPortalOverlay
import dev.livelydesk.ferric.ui.theme.FerricTheme
import dev.livelydesk.ferric.ui.theme.CoverShadeColors
import dev.livelydesk.ferric.ui.theme.FerricBackdropState
import dev.livelydesk.ferric.ui.theme.LegacyStaticBackdropBlurEffect
import dev.livelydesk.ferric.ui.theme.StaticLiquidGlassShaderEffect
import dev.livelydesk.ferric.ui.theme.LocalBackdropState
import dev.livelydesk.ferric.ui.theme.LocalFerricDialogHost
import dev.livelydesk.ferric.ui.theme.LocalFerricPalette
import dev.livelydesk.ferric.ui.theme.LocalFerricSheetHost
import dev.livelydesk.ferric.ui.theme.ferricBackdropSource
import dev.livelydesk.ferric.ui.theme.rememberFerricBackdropState
import dev.livelydesk.ferric.ui.theme.rememberFerricDialogHostState
import dev.livelydesk.ferric.ui.theme.rememberFerricSheetHostState
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import uniffi.ferric_mobile_ffi.FfiCardKind
import uniffi.ferric_mobile_ffi.FfiCollectionDetail
import uniffi.ferric_mobile_ffi.FfiTrack

class MainActivity : ComponentActivity() {
    private var controllerFuture: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val app = application as FerricApp
        val store = app.store
        store.bootstrapLibrary()
        if (savedInstanceState == null) {
            handlePairingIntent(intent, store)
        }

        setContent {
            val initialQuickResume = remember(app) {
                app.initialLaunchCompleted && app.shouldPlayResumeOpeningAnimation()
            }
            var showLaunchSplash by remember { mutableStateOf(!app.initialLaunchCompleted || initialQuickResume) }
            var shellMounted by remember { mutableStateOf(app.initialLaunchCompleted) }
            var isQuickResumeSplash by remember { mutableStateOf(initialQuickResume) }

            LaunchedEffect(initialQuickResume) {
                if (initialQuickResume) {
                    app.triggerBackgroundShaderPrewarm()
                    store.refreshStorageAndStats(allowCelebration = false)
                }
            }

            val rootLifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(rootLifecycleOwner, app, store) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_STOP -> app.markAppBackgrounded(isChangingConfigurations)
                        Lifecycle.Event.ON_START -> {
                            if (showLaunchSplash) {
                                // Clear any timestamp stamped if backgrounded mid-splash so a quick
                                // return later does not trigger a bogus resume splash.
                                app.clearPendingResumeSplash()
                            } else if (app.initialLaunchCompleted &&
                                shellMounted &&
                                app.shouldPlayResumeOpeningAnimation()
                            ) {
                                isQuickResumeSplash = true
                                showLaunchSplash = true
                                app.triggerBackgroundShaderPrewarm()
                                store.refreshStorageAndStats(allowCelebration = false)
                            }
                        }
                        else -> Unit
                    }
                }
                rootLifecycleOwner.lifecycle.addObserver(observer)
                onDispose { rootLifecycleOwner.lifecycle.removeObserver(observer) }
            }

            LaunchedEffect(showLaunchSplash) {
                if (!showLaunchSplash) {
                    shellMounted = true
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color(0xFF08090D)),
            ) {
                if (shellMounted) {
                    val initialThemePair = remember(store) { store.currentThemeAndShade() }
                    val themePair by remember(store) {
                        store.uiState
                            .map { it.themeConfig to it.coverShade }
                            .distinctUntilChanged()
                    }.collectAsStateWithLifecycle(initialValue = initialThemePair)
                    val (themeConfig, coverShade) = themePair
                    val backdropState = rememberFerricBackdropState()
                    LaunchedEffect(showLaunchSplash) {
                        if (!showLaunchSplash) {
                            backdropState.requestRefresh()
                            withFrameNanos {}
                            backdropState.requestRefresh()
                        }
                    }
                    val onLaunchWebLogin = remember(this@MainActivity, app) {
                        { target: WebLoginTarget ->
                            app.suppressNextResumeSplash()
                            startActivity(WebLoginActivity.createIntent(this@MainActivity, target))
                        }
                    }
                    val onOpenOutputSwitcher = remember(this@MainActivity, app, store) {
                        {
                            app.suppressNextResumeSplash()
                            OutputRouteHelper.openSystemOutputSwitcher(this@MainActivity)
                            store.refreshOutputRoute()
                        }
                    }
                    val onScanConnectQr = remember(this@MainActivity, app, store) {
                        {
                            app.suppressNextResumeSplash()
                            launchConnectQrScanner(store)
                        }
                    }

                    val isLightTheme = themeConfig?.backgroundMode == uniffi.ferric_mobile_ffi.FfiBackgroundMode.WARM_CREAM
                    val useLightSystemBars = isLightTheme && !showLaunchSplash
                    LaunchedEffect(useLightSystemBars) {
                        enableEdgeToEdge(
                            statusBarStyle = if (useLightSystemBars) {
                                SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                            } else {
                                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                            },
                            navigationBarStyle = if (useLightSystemBars) {
                                SystemBarStyle.light(
                                    android.graphics.Color.TRANSPARENT,
                                    android.graphics.Color.argb(0x80, 0x1B, 0x1B, 0x1B),
                                )
                            } else {
                                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                            },
                        )
                    }

                    FerricTheme(
                        themeConfig = themeConfig,
                        coverShade = coverShade,
                        backdropState = backdropState,
                    ) {
                        FerricMainShell(
                            store = store,
                            backdropState = backdropState,
                            showLaunchSplash = showLaunchSplash,
                            onLaunchWebLogin = onLaunchWebLogin,
                            onOpenOutputSwitcher = onOpenOutputSwitcher,
                            onScanConnectQr = onScanConnectQr,
                        )
                    }
                }

                if (showLaunchSplash) {
                    val onReadyToMount = remember { { shellMounted = true } }
                    val onSplashFinished = remember(app) {
                        {
                            app.initialLaunchCompleted = true
                            showLaunchSplash = false
                            isQuickResumeSplash = false
                        }
                    }
                    FerricLaunchSplash(
                        quickResume = isQuickResumeSplash,
                        onReadyToMountContent = onReadyToMount,
                        onFinished = onSplashFinished,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairingIntent(intent, (application as FerricApp).store)
    }

    private fun handlePairingIntent(intent: Intent?, store: CoreStateStore) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val data = intent.data ?: return
        if (!data.scheme.equals("ferric", ignoreCase = true) ||
            !data.host.equals("pair", ignoreCase = true)
        ) {
            return
        }
        val uriStr = data.toString().trim()
        if (!uriStr.startsWith("ferric://pair?")) return
        intent.data = null
        store.pairConnectQrUri(uriStr)
    }

    private fun launchConnectQrScanner(store: CoreStateStore) {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        runCatching {
            GmsBarcodeScanning.getClient(this, options)
                .startScan()
                .addOnSuccessListener { barcode ->
                    val raw = barcode.rawValue?.trim().orEmpty()
                    if (raw.startsWith("ferric://pair?")) {
                        store.pairConnectQrUri(raw)
                    } else if (raw.isNotEmpty()) {
                        store.postToast("Not a Ferric Connect QR code")
                    }
                }
                .addOnFailureListener {
                    store.postToast("QR scanner unavailable — scan with system camera or paste URI")
                }
        }.onFailure {
            store.postToast("QR scanner unavailable — scan with system camera or paste URI")
        }
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, FerricPlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        val store = (application as FerricApp).store
        store.refreshOutputRoute()
        store.onAppForegrounded()
    }

    override fun onStop() {
        (application as FerricApp).store.onAppBackgrounded()
        currentFocus?.let { focused ->
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(focused.windowToken, 0)
            focused.clearFocus()
        }
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    override fun onDestroy() {
        val store = (application as FerricApp).store
        val st = store.uiState.value
        val keepBackgroundSession = st.shouldPreserveSessionOnBack()
        if (isFinishing && !isChangingConfigurations && !keepBackgroundSession) {
            dev.livelydesk.ferric.widget.FerricWidgetUpdater.updateAllSync(
                applicationContext,
                overrideState = st.asStoppedDisplayState(),
                overrideProgress = store.playbackProgress.value,
                forceStopped = true,
            )
            runCatching {
                stopService(Intent(this, dev.livelydesk.ferric.playback.FerricPlaybackService::class.java))
            }
            store.shutdown(blocking = true)
        }
        super.onDestroy()
    }
}

@Composable
private fun FerricMainShell(
    store: CoreStateStore,
    backdropState: dev.livelydesk.ferric.ui.theme.FerricBackdropState,
    showLaunchSplash: Boolean,
    onLaunchWebLogin: (WebLoginTarget) -> Unit,
    onOpenOutputSwitcher: () -> Unit,
    onScanConnectQr: () -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val lifecycleOwner = LocalLifecycleOwner.current

    fun dismissSoftKeyboard() {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }
    val ioScope = rememberCoroutineScope()
    val palette = LocalFerricPalette.current
    val state by store.uiState.collectAsStateWithLifecycle()
    val socialState by store.socialState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val sheetHost = rememberFerricSheetHostState()
    val dialogHost = rememberFerricDialogHostState()
    val bgBackdropState = rememberFerricBackdropState(preBlur = true)
    val sheetBackdrop = rememberFerricBackdropState()
    val fullPlayerBackdrop = rememberFerricBackdropState()
    val popupSceneBackdrop = rememberFerricBackdropState()
    val hasActiveSheets = sheetHost.hasActiveSheets
    val hasActiveDialogs = dialogHost.hasActivePopups
    val hasActiveSnackbar = snackbarHostState.currentSnackbarData != null
    val hasTopPopup = hasActiveDialogs || hasActiveSnackbar || (!showLaunchSplash && state.startupUpdatePopup != null)

    var activeTab by rememberSaveable { mutableStateOf(FerricTab.HOME) }
    var outgoingTab by remember { mutableStateOf<FerricTab?>(null) }
    val mountedTabs = remember { mutableStateMapOf(FerricTab.HOME to true, activeTab to true) }
    val warmedTabs = remember { mutableStateMapOf(FerricTab.HOME to true, activeTab to true) }
    var slideDirection by remember { mutableIntStateOf(1) }
    var tabAnimGen by remember { mutableIntStateOf(0) }
    val tabAnimJobHolder = remember { arrayOfNulls<Job>(1) }
    val tabAnim = remember { Animatable(1f) }
    var dockCollapsed by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var activeSearchGenre by rememberSaveable { mutableStateOf<String?>(null) }

    // Persistent per-tab LazyListStates so scroll positions survive tab switches & FullPlayer open.
    val homeListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    val libraryListState = rememberLazyListState()
    val youListState = rememberLazyListState()
    val detailListState = rememberLazyListState()
    var socialTabIdx by rememberSaveable { mutableIntStateOf(0) }
    var pendingSocialPreviewId by rememberSaveable { mutableStateOf<String?>(null) }

    fun resetSearchToBrowseAll() {
        dismissSoftKeyboard()
        activeSearchGenre = null
        searchQuery = ""
        store.clearSearchResults()
        ioScope.launch { searchListState.scrollToItem(0) }
    }

    fun selectTab(nextTab: FerricTab) {
        if (activeTab == FerricTab.SEARCH && nextTab != FerricTab.SEARCH) {
            dismissSoftKeyboard()
        }
        pendingSocialPreviewId = null
        if (state.activeDetail != null) {
            store.closeDetail()
        }
        if (dockCollapsed) {
            dockCollapsed = false
        }
        val wasWarmed = warmedTabs[nextTab] == true
        mountedTabs[nextTab] = true
        warmedTabs[nextTab] = true
        if (nextTab == activeTab) {
            if (nextTab == FerricTab.SEARCH &&
                (searchQuery.isNotEmpty() || activeSearchGenre != null || state.searchResults.query.isNotEmpty())
            ) {
                resetSearchToBrowseAll()
            }
            return
        }
        val prev = activeTab
        val seq = tabAnimGen + 1
        tabAnimGen = seq
        slideDirection = if (nextTab.ordinal >= prev.ordinal) 1 else -1
        outgoingTab = prev
        activeTab = nextTab
        tabAnimJobHolder[0]?.cancel()
        tabAnimJobHolder[0] = ioScope.launch(start = CoroutineStart.UNDISPATCHED) {
            tabAnim.snapTo(0f)
            if (!wasWarmed) {
                withFrameNanos { }
            }
            try {
                tabAnim.animateTo(1f, tween(durationMillis = 400, easing = FerricPageEasing))
            } finally {
                if (tabAnimGen == seq) {
                    outgoingTab = null
                }
            }
        }
    }
    var showFullPlayer by rememberSaveable { mutableStateOf(false) }
    var showQueueSheet by rememberSaveable { mutableStateOf(false) }
    var showAccountsSheet by rememberSaveable { mutableStateOf(false) }
    var showConnectSheet by rememberSaveable { mutableStateOf(false) }
    var showEqSheet by rememberSaveable { mutableStateOf(false) }
    var showThemeSheet by rememberSaveable { mutableStateOf(false) }
    var themeSheetSettled by remember { mutableStateOf(false) }
    LaunchedEffect(showThemeSheet) {
        if (showThemeSheet) {
            themeSheetSettled = false
            delay(320L)
            themeSheetSettled = true
        } else {
            themeSheetSettled = false
        }
    }
    var showBgFramingEditor by rememberSaveable { mutableStateOf(false) }
    var showSettingsSheet by rememberSaveable { mutableStateOf(false) }
    var showAboutSheet by rememberSaveable { mutableStateOf(false) }
    var showStatsSheet by rememberSaveable { mutableStateOf(false) }
    var showRecapSheet by rememberSaveable { mutableStateOf(false) }
    var showSocialSheet by rememberSaveable { mutableStateOf(false) }
    var recapYear by rememberSaveable { mutableIntStateOf(Calendar.getInstance().get(Calendar.YEAR)) }
    var showShareCardSheet by rememberSaveable { mutableStateOf(false) }
    var shareCardInitialPosMs by rememberSaveable { mutableLongStateOf(0L) }
    var shareCardInitialMode by remember { mutableStateOf(ShareStudioMode.PHOTO) }
    var shareCardSeedTracks by remember { mutableStateOf<List<FfiTrack>>(emptyList()) }
    var shareCardSeedTitle by remember { mutableStateOf<String?>(null) }
    var shareCardSeedCoverUrl by remember { mutableStateOf<String?>(null) }
    var showCreatePlaylistDialog by rememberSaveable { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }
    var pendingTrackForPlaylist by remember { mutableStateOf<FfiTrack?>(null) }
    var pendingTrackForNewPlaylist by remember { mutableStateOf<FfiTrack?>(null) }
    var askedNotifPerm by rememberSaveable { mutableStateOf(false) }

    val currentListState: LazyListState = when {
        state.activeDetail != null -> detailListState
        activeTab == FerricTab.HOME -> homeListState
        activeTab == FerricTab.SEARCH -> searchListState
        activeTab == FerricTab.LIBRARY -> libraryListState
        else -> youListState
    }

    // Track scroll direction to morph the 4-tab Liquid Glass dock cleanly into a compact orb on scroll-down.
    var lastObservedDetailId by remember { mutableStateOf<String?>(null) }
    fun launchSocialPreview(targetId: String, openAction: () -> Unit) {
        if (state.activeDetail != null) {
            store.closeDetail()
        }
        lastObservedDetailId = null
        pendingSocialPreviewId = targetId
        showSocialSheet = false
        openAction()
    }

    LaunchedEffect(state.lastMigratedPlaylist) {
        val mig = state.lastMigratedPlaylist ?: return@LaunchedEffect
        if (pendingSocialPreviewId == mig.first) {
            pendingSocialPreviewId = mig.second
        }
    }

    LaunchedEffect(state.activeDetail?.id) {
        dockCollapsed = false
        val prevDetId = lastObservedDetailId
        val detId = state.activeDetail?.id
        lastObservedDetailId = detId
        if (detId != null) {
            detailListState.scrollToItem(0)
            if (detId != pendingSocialPreviewId) {
                pendingSocialPreviewId = null
            }
        } else if (prevDetId != null && prevDetId == pendingSocialPreviewId) {
            pendingSocialPreviewId = null
        }
    }

    LaunchedEffect(state.detailLoadFailureCount) {
        if (state.detailLoadFailureCount > 0L && pendingSocialPreviewId != null && state.activeDetail == null) {
            pendingSocialPreviewId = null
            showSocialSheet = true
        }
    }

    LaunchedEffect(showSocialSheet) {
        if (showSocialSheet) {
            pendingSocialPreviewId = null
        }
    }

    // Keep static background & backdrop frozen during sheet open animations (including Theme Studio's
    // 320ms slide-in) so full-screen FBO/RenderEffect re-records never drop opening frames.
    val freezeBgForSheet = hasActiveSheets && !(showThemeSheet && themeSheetSettled)

    LaunchedEffect(
        hasActiveSheets,
        showFullPlayer,
        showBgFramingEditor,
        activeTab,
        state.activeDetail?.id,
        palette.isLiquidGlass,
        palette.isLight,
        palette.accent,
        state.customBgImagePath,
        state.customBgDim,
        state.customBgBlur,
        state.customBgScale,
        state.customBgOffsetX,
        state.customBgOffsetY,
    ) {
        if (palette.isLiquidGlass && hasActiveSheets && !showBgFramingEditor) {
            sheetBackdrop.requestRefresh()
            withFrameNanos { }
            sheetBackdrop.requestRefresh()
            withFrameNanos { }
            sheetBackdrop.requestRefresh()
        }
    }

    // Refresh sheetBackdrop when static shader finishes updating while a sheet is open
    // without reading Compose state in FerricRoot (prevents 9Hz toImageBitmap feedback loop).
    LaunchedEffect(hasActiveSheets, showBgFramingEditor, palette.isLiquidGlass) {
        if (palette.isLiquidGlass && hasActiveSheets && !showBgFramingEditor) {
            bgBackdropState.staticShaderReadyTick.drop(1).collect {
                sheetBackdrop.requestRefresh()
            }
        }
    }

    LaunchedEffect(
        hasTopPopup,
        hasActiveSheets,
        showFullPlayer,
        showSocialSheet,
        showRecapSheet,
        showShareCardSheet,
        activeTab,
        state.activeDetail?.id,
        palette.isLiquidGlass,
    ) {
        if (palette.isLiquidGlass && hasTopPopup) {
            popupSceneBackdrop.requestRefresh()
            withFrameNanos { }
            popupSceneBackdrop.requestRefresh()
        }
    }

    val hasFullScreenOverlay = showFullPlayer || showSocialSheet || showShareCardSheet || showRecapSheet || showBgFramingEditor

    LaunchedEffect(
        hasFullScreenOverlay,
        freezeBgForSheet,
        state.currentTrack?.id,
        state.coverShade,
        palette.isLiquidGlass,
        palette.isLight,
        palette.canvas,
        palette.accent,
        state.themeConfig?.acrylicOpacity,
        state.themeConfig?.cornerRadiusPx,
        state.customBgImagePath,
        state.customBgDim,
        state.customBgBlur,
        state.customBgScale,
        state.customBgOffsetX,
        state.customBgOffsetY,
    ) {
        if (palette.isLiquidGlass && !hasFullScreenOverlay && !freezeBgForSheet) {
            bgBackdropState.requestRefresh()
            withFrameNanos { }
            bgBackdropState.requestRefresh()
            backdropState.requestRefresh()
            if (hasActiveSheets) {
                withFrameNanos { }
                sheetBackdrop.requestRefresh()
            }
        }
    }

    LaunchedEffect(
        activeTab,
        outgoingTab,
        state.activeDetail?.id,
        hasFullScreenOverlay,
        state.currentTrack?.id,
        palette.isLiquidGlass,
        showLaunchSplash,
    ) {
        if (palette.isLiquidGlass && !hasFullScreenOverlay && !showLaunchSplash) {
            backdropState.requestRefresh()
            if (hasActiveSheets) {
                sheetBackdrop.requestRefresh()
            }
            withFrameNanos { }
            backdropState.requestRefresh()
            if (outgoingTab == null) {
                withFrameNanos { }
                backdropState.requestRefresh()
            }
        }
    }

    // Keep floating bottom nav pill & mini-player optical refraction 100% real-time on every
    // frame of a tab slide so the glass behind the dock updates immediately with zero delay.
    LaunchedEffect(outgoingTab, hasFullScreenOverlay, palette.isLiquidGlass) {
        if (palette.isLiquidGlass && outgoingTab != null && !hasFullScreenOverlay) {
            snapshotFlow { tabAnim.value }.collect {
                backdropState.requestRefresh()
            }
        }
    }

    StaticLiquidGlassShaderEffect(
        backdrop = bgBackdropState,
        enabled = palette.isLiquidGlass,
        paused = freezeBgForSheet || hasFullScreenOverlay,
    )

    LegacyStaticBackdropBlurEffect(
        backdrop = backdropState,
        enabled = palette.isLiquidGlass,
        paused = freezeBgForSheet || hasFullScreenOverlay || (!showLaunchSplash && state.startupUpdatePopup != null),
        // API 28-30 toImageBitmap() is a blocking full-screen Picture render; keep transition and
        // scroll captures bounded so Mali/PowerVR/low-RAM devices stay smooth without jitter.
        throttleMs = if (outgoingTab != null) 64L else 100L,
        blurRadius = 8,
        saturation = 1.48f,
        maxDim = 144,
    )

    LaunchedEffect(currentListState, activeTab, state.activeDetail?.id, hasFullScreenOverlay, palette.isLiquidGlass) {
        var prevIndex = currentListState.firstVisibleItemIndex
        var prevOffset = currentListState.firstVisibleItemScrollOffset
        var lastRefreshIndex = prevIndex
        var lastRefreshOffset = prevOffset
        snapshotFlow {
            Triple(
                currentListState.firstVisibleItemIndex,
                currentListState.firstVisibleItemScrollOffset,
                currentListState.isScrollInProgress,
            )
        }
            .distinctUntilChanged()
            .collect { (index, offset, scrolling) ->
                if (palette.isLiquidGlass && !hasFullScreenOverlay) {
                    val movedEnough =
                        index != lastRefreshIndex || kotlin.math.abs(offset - lastRefreshOffset) >= 2
                    val settledWithDelta =
                        !scrolling && (index != lastRefreshIndex || offset != lastRefreshOffset)
                    if (movedEnough || settledWithDelta) {
                        backdropState.requestRefresh()
                        lastRefreshIndex = index
                        lastRefreshOffset = offset
                    }
                }
                if (index == 0 && offset < 48) {
                    dockCollapsed = false
                } else {
                    val scrollingDown = index > prevIndex || (index == prevIndex && offset - prevOffset > 28)
                    val scrollingUp = index < prevIndex || (index == prevIndex && prevOffset - offset > 28)
                    if (scrollingDown) dockCollapsed = true
                    else if (scrollingUp) dockCollapsed = false
                }
                prevIndex = index
                prevOffset = offset
            }
    }

    // Clear any lingering text-field focus ONLY on actual navigation/overlay transitions (leaving
    // Search or opening Detail/FullPlayer/Share Studio/sheets), never while actively typing inside
    // an open sheet when unrelated state (e.g. activeDetail) refreshes in the background.
    val prevFocusNav = remember {
        object {
            var tab: FerricTab = activeTab
            var detailId: String? = state.activeDetail?.id
            var fullPlayer: Boolean = showFullPlayer
            var shareCard: Boolean = showShareCardSheet
            var sheets: Boolean = hasActiveSheets
        }
    }
    LaunchedEffect(activeTab, state.activeDetail?.id, showFullPlayer, showShareCardSheet, hasActiveSheets) {
        val leftSearch = prevFocusNav.tab == FerricTab.SEARCH && activeTab != FerricTab.SEARCH
        val openedDetail = prevFocusNav.detailId == null && state.activeDetail != null && !hasActiveSheets && !showShareCardSheet
        val openedFullPlayer = !prevFocusNav.fullPlayer && showFullPlayer
        val openedShareCard = !prevFocusNav.shareCard && showShareCardSheet
        val openedSheet = !prevFocusNav.sheets && hasActiveSheets
        prevFocusNav.tab = activeTab
        prevFocusNav.detailId = state.activeDetail?.id
        prevFocusNav.fullPlayer = showFullPlayer
        prevFocusNav.shareCard = showShareCardSheet
        prevFocusNav.sheets = hasActiveSheets
        if (leftSearch || openedDetail || openedFullPlayer || openedShareCard || openedSheet) {
            dismissSoftKeyboard()
        }
    }

    // Dismiss keyboard focus whenever the activity moves to background (MainActivity.onStart/onStop
    // owns store.onAppForegrounded()/onAppBackgrounded() -> setAppForeground() so there is no duplicate race).
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                dismissSoftKeyboard()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { /* MediaSession notification permission handled gracefully if denied */ }

    // Request POST_NOTIFICATIONS on Android 13+ once when playback (local or remote mirror) starts so media controls appear.
    val displayPlaying = state.activeDisplayIsPlaying()
    LaunchedEffect(displayPlaying) {
        if (displayPlaying && !askedNotifPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            askedNotifPerm = true
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val audioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            store.scanDeviceMediaStore()
        }
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            store.scanSafFolder(uri)
        }
    }

    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        val pending = store.uiState.value.updateInstallState
        if (pending is ApkInstallStatus.NeedsInstallPermission &&
            InAppApkInstaller.canRequestPackageInstalls(context)
        ) {
            when (val res = InAppApkInstaller.launchApkInstaller(context, File(pending.apkPath))) {
                ApkInstallLaunchResult.Launched ->
                    store.markUpdateInstalling(pending.tag, pending.apkPath)
                ApkInstallLaunchResult.NeedsPermission ->
                    store.markUpdateNeedsPermission(pending.tag, pending.apkPath)
                is ApkInstallLaunchResult.Error ->
                    store.markUpdateInstallFailed(pending.tag, res.message)
            }
        }
    }

    fun launchVerifiedApkInstall(tag: String, apkPath: String) {
        when (val res = InAppApkInstaller.launchApkInstaller(context, File(apkPath))) {
            ApkInstallLaunchResult.Launched ->
                store.markUpdateInstalling(tag, apkPath)
            ApkInstallLaunchResult.NeedsPermission -> {
                store.markUpdateNeedsPermission(tag, apkPath)
                runCatching {
                    (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                    unknownSourcesLauncher.launch(
                        InAppApkInstaller.buildUnknownSourcesSettingsIntent(context),
                    )
                }.onFailure { err ->
                    store.markUpdateInstallFailed(
                        tag,
                        err.message ?: "Unable to open Install unknown apps settings",
                    )
                }
            }
            is ApkInstallLaunchResult.Error ->
                store.markUpdateInstallFailed(tag, res.message)
        }
    }

    LaunchedEffect(state.updateInstallState) {
        val st = state.updateInstallState
        if (st is ApkInstallStatus.ReadyToInstall) {
            launchVerifiedApkInstall(st.tag, st.apkPath)
        }
    }

    val importPlaylistLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            ioScope.launch(Dispatchers.IO) {
                val text = runCatchingCancelSafe {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
                if (!text.isNullOrBlank()) {
                    val baseName = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')
                        ?.ifBlank { "Imported Playlist" } ?: "Imported Playlist"
                    store.importPlaylistText(baseName, text)
                }
            }
        }
    }

    val importApoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            ioScope.launch(Dispatchers.IO) {
                val text = runCatchingCancelSafe {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
                if (!text.isNullOrBlank()) {
                    store.importEqApo(text)
                }
            }
        }
    }

    val importThemeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            ioScope.launch(Dispatchers.IO) {
                val text = runCatchingCancelSafe {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
                if (!text.isNullOrBlank()) {
                    store.importThemeJson(text)
                }
            }
        }
    }

    val importHistoryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            ioScope.launch(Dispatchers.IO) {
                val maxBytes = 16 * 1024 * 1024
                val text = runCatchingCancelSafe {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val buf = ByteArray(16 * 1024)
                        val out = java.io.ByteArrayOutputStream()
                        var total = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > maxBytes) {
                                store.postToast("Backup file exceeds 16 MB limit")
                                return@use null
                            }
                            out.write(buf, 0, n)
                        }
                        out.toString(Charsets.UTF_8.name())
                    }
                }.getOrNull()
                if (!text.isNullOrBlank()) {
                    store.importPlayHistoryBackupJson(text, recapYear)
                }
            }
        }
    }

    val exportDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val content = store.consumePendingExportText()
        if (uri != null && !content.isNullOrEmpty()) {
            ioScope.launch(Dispatchers.IO) {
                runCatchingCancelSafe {
                    context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                        it.write(content)
                    }
                }.onSuccess {
                    store.postToast("Export saved")
                }.onFailure { err ->
                    store.postToast("Export failed: ${err.message}")
                }
            }
        }
    }

    fun copyToClipboard(label: String, text: String, sensitive: Boolean = false) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(label, text)
        if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
        store.postToast("Copied $label")
    }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            store.clearStatusMessage()
        }
    }

    val downloadOfflineCb: (FfiTrack) -> Unit = remember(store) { { t -> store.downloadTrackOffline(t) } }
    val deleteOfflineCb: (String) -> Unit = remember(store) { { id -> store.deleteOfflineTrack(id) } }

    val hasActiveSearchContent = shouldHandleSearchBackToBrowse(
        isSearchTab = activeTab == FerricTab.SEARCH,
        hasDetail = state.activeDetail != null,
        showFullPlayer = showFullPlayer,
        showShareCard = showShareCardSheet,
        hasActiveSheets = hasActiveSheets,
        showLaunchSplash = showLaunchSplash,
        hasUpdatePopup = state.startupUpdatePopup != null,
        query = searchQuery,
        activeGenre = activeSearchGenre,
        resultQuery = state.searchResults.query,
    )

    BackHandler(
        enabled = !showRecapSheet &&
            !showSocialSheet &&
            !showShareCardSheet &&
            !showFullPlayer &&
            state.activeDetail == null &&
            !hasActiveSheets &&
            !showLaunchSplash &&
            state.startupUpdatePopup == null &&
            !hasActiveSearchContent &&
            state.shouldPreserveSessionOnBack(),
    ) {
        (context as? android.app.Activity)?.moveTaskToBack(true)
    }

    BackHandler(enabled = showBgFramingEditor || showSocialSheet || showRecapSheet || showShareCardSheet || showFullPlayer || state.activeDetail != null || hasActiveSearchContent) {
        when {
            showBgFramingEditor -> {
                showBgFramingEditor = false
                showThemeSheet = true
            }
            showSocialSheet -> showSocialSheet = false
            showRecapSheet -> showRecapSheet = false
            showShareCardSheet -> showShareCardSheet = false
            showFullPlayer -> showFullPlayer = false
            state.activeDetail != null -> {
                val closingId = state.activeDetail?.id
                store.closeDetail()
                if (closingId != null && closingId == pendingSocialPreviewId) {
                    pendingSocialPreviewId = null
                    showSocialSheet = true
                }
            }
            else -> resetSearchToBrowseAll()
        }
    }

    val seasonalLedges = remember { SeasonalLedgeRegistry() }
    var needsBackdropRehydrateAfterTrim by remember { mutableStateOf(false) }
    val latestIsLiquidGlass by rememberUpdatedState(palette.isLiquidGlass)
    val latestHasFullScreenOverlay by rememberUpdatedState(hasFullScreenOverlay)
    val latestFreezeBgForSheet by rememberUpdatedState(freezeBgForSheet)
    val latestShowLaunchSplash by rememberUpdatedState(showLaunchSplash)
    // Collect directly in composition scope (not collectAsStateWithLifecycle STARTED) so Android's
    // background onTrimMemory releases cached GPU/software bitmaps immediately while backgrounded,
    // and then ON_START cleanly re-captures 1:1 Liquid Glass on foreground return.
    LaunchedEffect(store) {
        store.trimMemoryTick.drop(1).collect {
            bgBackdropState.releaseCaches()
            backdropState.releaseCaches()
            sheetBackdrop.releaseCaches()
            fullPlayerBackdrop.releaseCaches()
            popupSceneBackdrop.releaseCaches()
            seasonalLedges.releaseCaches()
            needsBackdropRehydrateAfterTrim = true
        }
    }
    DisposableEffect(lifecycleOwner) {
        val trimRehydrateObs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START && needsBackdropRehydrateAfterTrim) {
                needsBackdropRehydrateAfterTrim = false
                if (latestIsLiquidGlass && !latestShowLaunchSplash) {
                    if (!latestHasFullScreenOverlay && !latestFreezeBgForSheet) {
                        bgBackdropState.requestRefresh()
                    }
                    backdropState.requestRefresh()
                    sheetBackdrop.requestRefresh()
                    fullPlayerBackdrop.requestRefresh()
                    popupSceneBackdrop.requestRefresh()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(trimRehydrateObs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(trimRehydrateObs) }
    }
    CompositionLocalProvider(
        LocalFerricSheetHost provides sheetHost,
        LocalFerricDialogHost provides dialogHost,
        LocalSeasonalLedges provides seasonalLedges,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.canvas),
        ) {
            // Unified scene capture strictly while an in-window Dialog, 3-dot Menu, Toast, or
            // Update Popup is visible — guarantees authentic Home-Pill AGSL lens distortion over
            // EVERY screen including RecapSheet, SocialSheet, ShareCardSheet, FullPlayer & Sheets.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .ferricBackdropSource(popupSceneBackdrop, enabled = palette.isLiquidGlass && hasTopPopup),
            ) {
            // Layer 1A: Isolated skippable static background so unrelated FerricRoot recompositions
            // (playback progress, nav state, snackbars) never spuriously re-record bgBackdropState.
            val onMainBgLoaded = remember(bgBackdropState, backdropState, sheetBackdrop) {
                {
                    bgBackdropState.requestRefresh()
                    backdropState.requestRefresh()
                    sheetBackdrop.requestRefresh()
                }
            }
            MainStaticBackdropLayer(
                bgBackdropState = bgBackdropState,
                enabled = palette.isLiquidGlass && !hasFullScreenOverlay,
                freezeCapture = freezeBgForSheet,
                customBgPath = state.customBgImagePath,
                customBgDim = state.customBgDim,
                customBgBlur = state.customBgBlur,
                customBgScale = state.customBgScale,
                customBgOffsetX = state.customBgOffsetX,
                customBgOffsetY = state.customBgOffsetY,
                coverShade = state.coverShade,
                baseCanvas = palette.canvas,
                isLiquidGlass = palette.isLiquidGlass,
                isLight = palette.isLight,
                onLoaded = onMainBgLoaded,
            )

            // Active screen host captured into sheetBackdrop ONLY when a sheet is open
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .ferricBackdropSource(sheetBackdrop, enabled = palette.isLiquidGlass && hasActiveSheets),
            ) {
                val isTabSliding = outgoingTab != null

                // Layer 1B: Full-screen scrollable canvas captured into backdropState so the
                // floating Liquid Glass dock & mini-player refract scrolling album art & cards
                // in real-time during both scrolling and tab transitions.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .ferricBackdropSource(
                            backdrop = backdropState,
                            enabled = palette.isLiquidGlass && !hasFullScreenOverlay,
                            freezeCapture = freezeBgForSheet,
                        ),
                ) {
                    if (palette.isLiquidGlass) {
                        Spacer(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawBehind {
                                    if (bgBackdropState.hasRecorded) {
                                        drawLayer(bgBackdropState.graphicsLayer)
                                    }
                                },
                        )
                    }

                    // Pre-warm unvisited tab compositions + LazyColumn display lists only after LaunchSplash
                    // has exited so cold-start intro animation frames never compete with hidden tabs.
                    LaunchedEffect(showLaunchSplash) {
                        if (showLaunchSplash) return@LaunchedEffect
                        delay(420L)
                        for (tab in listOf(FerricTab.SEARCH, FerricTab.LIBRARY, FerricTab.YOU)) {
                            if (mountedTabs[tab] != true) {
                                mountedTabs[tab] = true
                                withFrameNanos {}
                                withFrameNanos {}
                                warmedTabs[tab] = true
                                delay(220L)
                            }
                        }
                    }

                    val copyTrackLinkCb: (FfiTrack) -> Unit = remember(store, context) {
                        { t ->
                            store.buildTrackShareLink(t) { link ->
                                if (link != null) copyToClipboard("Track Link", link)
                            }
                        }
                    }
                    val homeRefreshCb: () -> Unit = remember(store) {
                        { store.loadHome(forceRefresh = true, moodIdx = null) }
                    }
                    val homeLoadMoreCb: () -> Unit = remember(store) { { store.loadHomeMore() } }
                    val homeSelectMoodCb: (Int?) -> Unit = remember(store) {
                        { idx -> store.loadHome(forceRefresh = false, moodIdx = idx) }
                    }
                    val openConnectCb: () -> Unit = remember { { showConnectSheet = true } }
                    val openSocialCb: () -> Unit = remember(store) {
                        {
                            store.pokeSocialPresenceForOpen()
                            store.refreshSocialAll()
                            showSocialSheet = true
                        }
                    }
                    val openStatsCb: () -> Unit = remember { { showStatsSheet = true } }
                    val openPlaylistCb: (String) -> Unit = remember(store) { { id -> store.openPlaylistDetail(id) } }
                    val openLikedCb: () -> Unit = remember(store) { { store.openLikedDetail() } }
                    val playQueueCb: (List<FfiTrack>, Int, String) -> Unit = remember(store) {
                        { list, idx, ctx -> store.playQueue(list, idx, ctx) }
                    }
                    val shuffleQueueCb: (List<FfiTrack>, String) -> Unit = remember(store) {
                        { list, ctx -> store.shuffleQueue(list, ctx) }
                    }
                    val openStationCb: (String) -> Unit = remember(store) { { id -> store.openStation(id) } }
                    val openShelfCardCb: (uniffi.ferric_mobile_ffi.FfiShelfCard) -> Unit = remember(store) {
                        { card ->
                            val bid = card.browseId?.trim().orEmpty()
                            val spTrackId = when {
                                bid.startsWith("spotify:track:") ->
                                    bid.removePrefix("spotify:track:").takeIf { it.isNotBlank() && !it.contains(':') }
                                bid.startsWith("spotify:") ->
                                    bid.removePrefix("spotify:").takeIf { it.isNotBlank() && !it.contains(':') }
                                else -> null
                            }
                            if (spTrackId != null) {
                                val track = FfiTrack(
                                    id = "spotify:$spTrackId",
                                    title = card.title.ifBlank { "Spotify Track" },
                                    artist = card.subtitle.ifBlank { "Spotify" },
                                    album = "",
                                    durationMs = 0uL,
                                    path = null,
                                    source = uniffi.ferric_mobile_ffi.FfiTrackSource.SPOTIFY,
                                    codec = "SPOTIFY",
                                    sampleRate = 44_100u,
                                    bitDepth = 16u,
                                    bitrateKbps = 160u,
                                    spotifyId = spTrackId,
                                    youtubeVideoId = null,
                                    thumbnailUrl = card.thumbnailUrl,
                                    replayGainDb = 0,
                                    liked = false,
                                )
                                store.playQueue(listOf(track), 0, card.title.ifBlank { "Spotify" })
                            } else if (bid.isNotBlank()) {
                                store.openBrowseDetail(bid, card.kind)
                            }
                        }
                    }
                    val toggleLikeCb: (String) -> Unit = remember(store) { { id -> store.toggleLike(id) } }
                    val playNextCb: (FfiTrack) -> Unit = remember(store) { { t -> store.playNext(t) } }
                    val addToQueueCb: (FfiTrack) -> Unit = remember(store) { { t -> store.appendToQueue(t) } }
                    val addToPlaylistCb: (FfiTrack) -> Unit = remember { { t -> pendingTrackForPlaylist = t } }
                    val openArtistCb: (String) -> Unit = remember(store) { { art -> store.openArtistDetail(art) } }
                    val instantLocalSearchCb: (String) -> Unit = remember(store) { { q -> store.instantSearchLocal(q) } }
                    val onlineSearchCb: (String) -> Unit = remember(store) { { q -> store.searchOnline(q) } }
                    val browseGenreCb: (String) -> Unit = remember(store) { { g -> store.browseGenre(g) } }
                    val clearRecentSearchesCb: () -> Unit = remember(store) { { store.clearRecentSearches() } }
                    val importUrlCb: (String) -> Unit = remember(store) { { url -> store.importPublicUrl(url) } }
                    val openAlbumCb: (String, String) -> Unit = remember(store) { { alb, art -> store.openAlbumDetail(alb, art) } }
                    val openLocalCollectionCb: (String, String, List<FfiTrack>) -> Unit = remember(store) {
                        { title, sub, tracks -> store.openLocalCollectionDetail(title, sub, tracks) }
                    }
                    val setPlaylistFilterCb: (uniffi.ferric_mobile_ffi.FfiPlaylistSourceFilter) -> Unit = remember(store) {
                        { f -> store.setPlaylistFilter(f) }
                    }
                    val cyclePlaylistSortCb: () -> Unit = remember(store) { { store.cyclePlaylistSort() } }
                    val createPlaylistReqCb: () -> Unit = remember {
                        {
                            pendingTrackForNewPlaylist = null
                            newPlaylistName = ""
                            showCreatePlaylistDialog = true
                        }
                    }
                    val importPlaylistCb: () -> Unit = remember(context) {
                        {
                            (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                            importPlaylistLauncher.launch(arrayOf("*/*"))
                        }
                    }
                    val scanPhoneMusicCb: () -> Unit = remember(context, store) {
                        {
                            val hasPerm = ContextCompat.checkSelfPermission(
                                context,
                                audioPermission,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasPerm) {
                                store.scanDeviceMediaStore()
                            } else {
                                (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                                audioPermissionLauncher.launch(audioPermission)
                            }
                        }
                    }
                    val pickSafFolderCb: () -> Unit = remember(context) {
                        {
                            (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                            safFolderLauncher.launch(null)
                        }
                    }
                    val openHistoryCb: () -> Unit = remember(store) {
                        {
                            val rec = store.uiState.value.recentTracks
                            store.openLocalCollectionDetail(
                                "Listening History",
                                "${rec.size} recent tracks",
                                rec,
                            )
                        }
                    }
                    val openThemeStudioCb: () -> Unit = remember { { showThemeSheet = true } }
                    val openEqualizerCb: () -> Unit = remember { { showEqSheet = true } }
                    val signInYtmCb: () -> Unit = remember(onLaunchWebLogin) { { onLaunchWebLogin(WebLoginTarget.YOUTUBE_MUSIC) } }
                    val syncYtmCb: () -> Unit = remember(store) { { store.syncYtm() } }
                    val signInSpotifyCb: () -> Unit = remember(onLaunchWebLogin) { { onLaunchWebLogin(WebLoginTarget.SPOTIFY) } }
                    val syncSpotifyCb: () -> Unit = remember(store) { { store.syncSpotify() } }
                    val openAccountsCb: () -> Unit = remember { { showAccountsSheet = true } }
                    val openSettingsCb: () -> Unit = remember { { showSettingsSheet = true } }
                    val openAboutCb: () -> Unit = remember { { showAboutSheet = true } }
                    val searchQueryChangeCb: (String) -> Unit = remember { { q -> searchQuery = q } }
                    val searchGenreChangeCb: (String?) -> Unit = remember { { g -> activeSearchGenre = g } }

                    CompositionLocalProvider(
                        LocalBackdropState provides if (palette.isLiquidGlass) bgBackdropState else null,
                    ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding(),
                ) {
                val cachedDetailRef = remember { arrayOfNulls<FfiCollectionDetail>(1) }
                if (state.activeDetail != null) {
                    cachedDetailRef[0] = state.activeDetail
                }
                val cachedDetail = cachedDetailRef[0]
                val isDetailShowing = state.activeDetail != null
                val detailHidden = isDetailShowing

                // Keep visited tabs mounted (preserving scroll & images) while animating a silky
                // zero-blink, zero-bounce simultaneous cross-fade + subtle directional glide (ModulateAlpha).
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .layout { measurable, constraints ->
                            if (detailHidden) {
                                layout(0, 0) {}
                            } else {
                                val placeable = measurable.measure(constraints)
                                layout(placeable.width, placeable.height) {
                                    placeable.placeRelative(0, 0)
                                }
                            }
                        },
                ) {
                    FerricTab.entries.forEach { tab ->
                        if (mountedTabs[tab] != true) return@forEach
                        val isIncoming = tab == activeTab
                        val isOutgoing = tab == outgoingTab
                        val tabVisible = !detailHidden && (isIncoming || isOutgoing)
                        val needsWarmMeasure = !detailHidden && warmedTabs[tab] != true
                        val retainedStateRef = remember(tab) { Array(1) { state } }
                        if (tabVisible) {
                            retainedStateRef[0] = state
                        }
                        val tabState = retainedStateRef[0]
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .layout { measurable, constraints ->
                                    if (!isIncoming && !isOutgoing && !needsWarmMeasure) {
                                        layout(0, 0) {}
                                    } else {
                                        val placeable = measurable.measure(constraints)
                                        layout(placeable.width, placeable.height) {
                                            placeable.placeRelative(0, 0)
                                        }
                                    }
                                }
                                .graphicsLayer {
                                    when {
                                        !isIncoming && !isOutgoing -> {
                                            compositingStrategy = CompositingStrategy.Auto
                                            translationX = 0f
                                            scaleX = 1f
                                            scaleY = 1f
                                            alpha = 0f
                                        }
                                        !isTabSliding -> {
                                            compositingStrategy = CompositingStrategy.Auto
                                            translationX = 0f
                                            scaleX = 1f
                                            scaleY = 1f
                                            alpha = 1f
                                        }
                                        else -> {
                                            val p = tabAnim.value
                                            val shiftPx = 44.dp.toPx()
                                            when {
                                                isIncoming -> {
                                                    val a = ((p - 0.12f) / 0.58f).coerceIn(0f, 1f)
                                                    compositingStrategy = if (a < 0.995f) {
                                                        CompositingStrategy.Offscreen
                                                    } else {
                                                        CompositingStrategy.Auto
                                                    }
                                                    val s = 0.976f + 0.024f * p
                                                    alpha = a
                                                    translationX = slideDirection * shiftPx * (1f - p)
                                                    scaleX = s
                                                    scaleY = s
                                                }
                                                isOutgoing -> {
                                                    val a = (1f - p / 0.46f).coerceIn(0f, 1f)
                                                    compositingStrategy = if (a in 0.005f..0.995f) {
                                                        CompositingStrategy.Offscreen
                                                    } else {
                                                        CompositingStrategy.Auto
                                                    }
                                                    val s = 1f - 0.024f * p
                                                    alpha = a
                                                    translationX = -slideDirection * shiftPx * 0.55f * p
                                                    scaleX = s
                                                    scaleY = s
                                                }
                                                else -> {
                                                    compositingStrategy = CompositingStrategy.Auto
                                                    alpha = 0f
                                                    translationX = 0f
                                                    scaleX = 1f
                                                    scaleY = 1f
                                                }
                                            }
                                        }
                                    }
                                },
                        ) {
                            when (tab) {
                                FerricTab.HOME -> HomeScreen(
                                    state = tabState,
                                    listState = homeListState,
                                    onRefresh = homeRefreshCb,
                                    onLoadMoreHome = homeLoadMoreCb,
                                    onSelectMood = homeSelectMoodCb,
                                    onOpenConnect = openConnectCb,
                                    onOpenSocial = openSocialCb,
                                    socialUnreadCount = socialState.inbox?.totalUnread?.toInt() ?: 0,
                                    onOpenStats = openStatsCb,
                                    onOpenPlaylist = openPlaylistCb,
                                    onOpenLikedDetail = openLikedCb,
                                    onPlayQueue = playQueueCb,
                                    onShuffleQueue = shuffleQueueCb,
                                    onOpenStation = openStationCb,
                                    onOpenShelfCard = openShelfCardCb,
                                    onToggleLike = toggleLikeCb,
                                    onPlayNext = playNextCb,
                                    onAddToQueue = addToQueueCb,
                                    onAddToPlaylist = addToPlaylistCb,
                                    onCopyTrackLink = copyTrackLinkCb,
                                    onOpenArtist = openArtistCb,
                                    onDownloadOffline = downloadOfflineCb,
                                    onDeleteOffline = deleteOfflineCb,
                                )

                                FerricTab.SEARCH -> SearchScreen(
                                    state = tabState,
                                    listState = searchListState,
                                    query = searchQuery,
                                    onQueryChange = searchQueryChangeCb,
                                    activeGenre = activeSearchGenre,
                                    onActiveGenreChange = searchGenreChangeCb,
                                    onInstantLocalSearch = instantLocalSearchCb,
                                    onOnlineSearch = onlineSearchCb,
                                    onBrowseGenre = browseGenreCb,
                                    onClearRecentSearches = clearRecentSearchesCb,
                                    onImportUrl = importUrlCb,
                                    onPlayQueue = playQueueCb,
                                    onOpenCard = openShelfCardCb,
                                    onToggleLike = toggleLikeCb,
                                    onPlayNext = playNextCb,
                                    onAddToQueue = addToQueueCb,
                                    onAddToPlaylist = addToPlaylistCb,
                                    onCopyTrackLink = copyTrackLinkCb,
                                    onOpenArtist = openArtistCb,
                                    onDownloadOffline = downloadOfflineCb,
                                    onDeleteOffline = deleteOfflineCb,
                                )

                                FerricTab.LIBRARY -> LibraryScreen(
                                    state = tabState,
                                    listState = libraryListState,
                                    onPlayQueue = playQueueCb,
                                    onOpenPlaylist = openPlaylistCb,
                                    onOpenAlbum = openAlbumCb,
                                    onOpenArtist = openArtistCb,
                                    onOpenLikedDetail = openLikedCb,
                                    onOpenLocalCollection = openLocalCollectionCb,
                                    onSetPlaylistFilter = setPlaylistFilterCb,
                                    onCyclePlaylistSort = cyclePlaylistSortCb,
                                    onCreatePlaylistRequest = createPlaylistReqCb,
                                    onImportPlaylistFile = importPlaylistCb,
                                    onScanPhoneMusic = scanPhoneMusicCb,
                                    onPickSafFolder = pickSafFolderCb,
                                    onToggleLike = toggleLikeCb,
                                    onPlayNext = playNextCb,
                                    onAddToQueue = addToQueueCb,
                                    onAddToPlaylist = addToPlaylistCb,
                                    onCopyTrackLink = copyTrackLinkCb,
                                    onDownloadOffline = downloadOfflineCb,
                                    onDeleteOffline = deleteOfflineCb,
                                )

                                FerricTab.YOU -> YouScreen(
                                    state = tabState,
                                    listState = youListState,
                                    onOpenHistory = openHistoryCb,
                                    onOpenStats = openStatsCb,
                                    onOpenSocial = openSocialCb,
                                    socialUnreadCount = socialState.inbox?.totalUnread?.toInt() ?: 0,
                                    onOpenConnect = openConnectCb,
                                    onOpenThemeStudio = openThemeStudioCb,
                                    onOpenEqualizer = openEqualizerCb,
                                    onSignInYtm = signInYtmCb,
                                    onSyncYtm = syncYtmCb,
                                    onSignInSpotify = signInSpotifyCb,
                                    onSyncSpotify = syncSpotifyCb,
                                    onOpenAccounts = openAccountsCb,
                                    onOpenSettings = openSettingsCb,
                                    onOpenAbout = openAboutCb,
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = isDetailShowing,
                    enter = slideInHorizontally(animationSpec = tween(durationMillis = FERRIC_PAGE_MS, easing = FerricPageEasing)) { it / 4 } +
                        scaleIn(initialScale = 0.965f, animationSpec = tween(durationMillis = FERRIC_PAGE_MS, easing = FerricPageEasing)) +
                        fadeIn(tween(durationMillis = 360, easing = FerricPageEasing)),
                    exit = slideOutHorizontally(animationSpec = tween(durationMillis = 340, easing = FerricPageEasing)) { it / 5 } +
                        scaleOut(targetScale = 0.97f, animationSpec = tween(durationMillis = 340, easing = FerricPageEasing)) +
                        fadeOut(tween(durationMillis = 300, easing = FerricPageEasing)),
                ) {
                    val detail = state.activeDetail ?: cachedDetail
                    if (detail != null) {
                        val savedMatchState by produceState<uniffi.ferric_mobile_ffi.FfiPlaylist?>(
                            initialValue = if (detail.isEditablePlaylist || detail.id == "liked") {
                                null
                            } else {
                                store.findMatchingSavedPlaylist(detail)
                            },
                            key1 = detail.id,
                            key2 = detail.title,
                            key3 = Triple(detail.tracks.size, state.libraryRevision, state.allPlaylists.size),
                        ) {
                            value = if (detail.isEditablePlaylist || detail.id == "liked") {
                                null
                            } else {
                                store.findMatchingSavedPlaylist(detail)
                            }
                            if (!detail.isEditablePlaylist && detail.id != "liked") {
                                value = store.findMatchingSavedPlaylistSuspend(detail)
                            }
                        }
                        val savedMatch = savedMatchState
                        val (detailSaveAction, detailSaveLabel, detailAlreadySaved) = when {
                            savedMatch != null -> {
                                Triple<(() -> Unit)?, String, Boolean>(
                                    { store.openPlaylistDetail(savedMatch.id, state.detailSort) },
                                    "Saved · Open",
                                    true,
                                )
                            }
                            detail.id.startsWith("sp:playlist:") -> {
                                val pid = detail.id.removePrefix("sp:playlist:")
                                Triple<(() -> Unit)?, String, Boolean>(
                                    { store.followAndImportSpotifyPlaylist(pid) },
                                    "Save to Library",
                                    false,
                                )
                            }
                            detail.id.startsWith("social:playlist:") -> {
                                val pid = detail.id.removePrefix("social:playlist:")
                                Triple<(() -> Unit)?, String, Boolean>(
                                    { store.saveSocialSharedPlaylist(pid) },
                                    "Save to Library",
                                    false,
                                )
                            }
                            !detail.isEditablePlaylist && detail.id != "liked" && detail.tracks.isNotEmpty() -> {
                                Triple<(() -> Unit)?, String, Boolean>(
                                    { store.saveCollectionAsPlaylist(detail) },
                                    "Save as Playlist",
                                    false,
                                )
                            }
                            else -> Triple<(() -> Unit)?, String, Boolean>(null, "Save to Library", false)
                        }
                        DetailScreen(
                            detail = detail,
                            detailSort = state.detailSort,
                            currentTrackId = state.currentTrack?.id,
                            offlineTrackIds = state.offlineTrackIds,
                            downloadProgress = state.downloadProgress,
                            hasCustomBackdrop = !state.customBgImagePath.isNullOrBlank(),
                            listState = detailListState,
                            onBack = {
                                val closingId = state.activeDetail?.id
                                store.closeDetail()
                                if (closingId != null && closingId == pendingSocialPreviewId) {
                                    pendingSocialPreviewId = null
                                    showSocialSheet = true
                                }
                            },
                            onPlayQueue = { list, idx, ctx -> store.playQueue(list, idx, ctx) },
                            onShuffleQueue = { list, ctx -> store.shuffleQueue(list, ctx) },
                            onSaveToLibrary = detailSaveAction,
                            saveToLibraryLabel = detailSaveLabel,
                            isAlreadySavedInLibrary = detailAlreadySaved,
                            onCreatePoster = {
                                shareCardInitialPosMs = store.playbackProgress.value.positionMs
                                shareCardInitialMode = ShareStudioMode.POSTER
                                shareCardSeedTracks = detail.tracks
                                shareCardSeedTitle = detail.title
                                shareCardSeedCoverUrl = detail.thumbnailUrl
                                showShareCardSheet = true
                            },
                            onCycleSort = { store.cycleDetailSort() },
                            onDeduplicate = { store.deduplicatePlaylist(detail.id) },
                            onSyncToAccount = { store.pushLocalPlaylistToCloud(detail.id) },
                            onDownloadCollection = { store.downloadTracksOffline(detail.tracks) },
                            onDownloadTrack = { t -> store.downloadTrackOffline(t) },
                            onDeleteOfflineTrack = { id -> store.deleteOfflineTrack(id) },
                            onCopyShareLink = {
                                detail.shareUrl?.let { copyToClipboard("Ferric Link", it) }
                            },
                            onCopyTracklist = {
                                store.buildDetailShareTracklist(detail) { txt ->
                                    copyToClipboard("Ferric Tracklist", txt)
                                }
                            },
                            onExportCsv = {
                                store.buildDetailCsv(detail) { csv ->
                                    store.setPendingExportText(csv)
                                    (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                                    exportDocLauncher.launch("${detail.title.replace(' ', '_')}.csv")
                                }
                            },
                            onRenamePlaylist = { name -> store.renamePlaylist(detail.id, name) },
                            onDeletePlaylist = { store.deletePlaylist(detail.id) },
                            onToggleLike = { id -> store.toggleLike(id) },
                            onPlayNext = { t -> store.playNext(t) },
                            onAddToQueue = { t -> store.appendToQueue(t) },
                            onAddToPlaylist = { t -> pendingTrackForPlaylist = t },
                            onCopyTrackLink = { t ->
                                store.buildTrackShareLink(t) { link ->
                                    if (link != null) copyToClipboard("Track Link", link)
                                }
                            },
                            onOpenArtist = { artist -> store.openArtistDetail(artist) },
                            onRemoveFromPlaylist = { trackId -> store.removeTrackFromPlaylist(detail.id, trackId) },
                        )
                    }
                }
            }
            }
        }

        // Layer 2: Floating Optical Liquid Glass Dock + Mini-Player Pill (unmounted while FullPlayer covers)
        AnimatedVisibility(
            visible = !showFullPlayer,
            enter = slideInVertically(animationSpec = tween(durationMillis = FERRIC_MOTION_MS, easing = FerricEaseOut)) { it / 2 } +
                scaleIn(initialScale = 0.94f, animationSpec = tween(durationMillis = FERRIC_MOTION_MS, easing = FerricEaseOut)) +
                fadeIn(tween(durationMillis = FERRIC_MOTION_MS, easing = FerricEaseOut)),
            exit = slideOutVertically(animationSpec = tween(durationMillis = 220, easing = FerricEaseOut)) { it / 3 } +
                fadeOut(tween(durationMillis = 200, easing = FerricEaseOut)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding(),
        ) {
            FloatingLiquidGlassDock(
                state = state,
                progressFlow = store.playbackProgress,
                activeTab = activeTab,
                isDetailOpen = state.activeDetail != null,
                isCollapsed = dockCollapsed,
                onSelectTab = { tab -> selectTab(tab) },
                onExpandDock = { dockCollapsed = false },
                onTogglePlayPause = { store.togglePlayPause() },
                onNext = { store.next() },
                onPrev = { store.prev() },
                onDismissStop = { store.stopAndDismissMiniPlayer() },
                onToggleLike = { id -> store.toggleLike(id) },
                onOpenFullPlayer = { showFullPlayer = true },
                onOpenConnect = { showConnectSheet = true },
            )
        }

        // Layer 3: Full Player rendered as sibling overlay (preserves all tab scroll positions!)
        AnimatedVisibility(
            visible = showFullPlayer,
            enter = slideInVertically(animationSpec = tween(durationMillis = FERRIC_SHEET_MS, easing = FerricPageEasing)) { it / 3 } +
                scaleIn(initialScale = 0.95f, animationSpec = tween(durationMillis = FERRIC_SHEET_MS, easing = FerricPageEasing)) +
                fadeIn(tween(durationMillis = FERRIC_MOTION_MS, easing = FerricPageEasing)),
            exit = slideOutVertically(animationSpec = tween(durationMillis = 360, easing = FerricPageEasing)) { it / 4 } +
                scaleOut(targetScale = 0.965f, animationSpec = tween(durationMillis = 360, easing = FerricPageEasing)) +
                fadeOut(tween(durationMillis = 320, easing = FerricPageEasing)),
        ) {
            FullPlayerScreen(
                state = state,
                progressFlow = store.playbackProgress,
                overlayBackdrop = fullPlayerBackdrop,
                hasExternalOverlay = hasActiveSheets || hasTopPopup,
                onCollapse = { showFullPlayer = false },
                onTogglePlayPause = { store.togglePlayPause() },
                onNext = { store.next() },
                onPrev = { store.prev() },
                onSeek = { pos -> store.seekTo(pos) },
                onSetVolume = { id, vol -> store.setConnectVolume(id, vol, persist = true) },
                onPreviewVolume = { id, vol -> store.setConnectVolume(id, vol, persist = false) },
                onToggleShuffle = { store.toggleShuffle() },
                onCycleRepeat = { store.cycleRepeat() },
                onToggleLike = { id -> store.toggleLike(id) },
                onSetSleepTimerMinutes = { mins -> store.setSleepTimerMinutes(mins) },
                onSetPlaybackSpeed = { spd ->
                    state.dspSettings?.let { dsp -> store.updateDsp(dsp.copy(playbackSpeed = spd)) }
                },
                onOpenArtist = { artist -> store.openArtistDetail(artist) },
                onOpenQueue = { showQueueSheet = true },
                onOpenEqualizer = { showEqSheet = true },
                onOpenThemeStudio = { showThemeSheet = true },
                onOpenConnect = { showConnectSheet = true },
                onOpenShareCard = {
                    shareCardInitialPosMs = store.playbackProgress.value.positionMs
                    shareCardInitialMode = ShareStudioMode.PHOTO
                    shareCardSeedTracks = emptyList()
                    shareCardSeedTitle = null
                    shareCardSeedCoverUrl = null
                    showShareCardSheet = true
                },
                onOpenOutputSwitcher = onOpenOutputSwitcher,
                onLoadLyrics = { store.loadLyricsForCurrent() },
                onNudgeLyricsOffset = { delta -> store.nudgeLyricsOffsetMs(delta) },
                    onResolveVideo = { store.resolveVideoForCurrent() },
                    onDownloadTrack = downloadOfflineCb,
                    onDeleteOfflineTrack = deleteOfflineCb,
                )
            }
        }

        // Layer 3b: Full-Screen Share Studio (Photo · Video · Poster)
        val hasShareStudioContent = state.activeDisplayTrack() != null || shareCardSeedTracks.isNotEmpty()
        LaunchedEffect(showShareCardSheet, hasShareStudioContent) {
            if (showShareCardSheet && !hasShareStudioContent) {
                showShareCardSheet = false
            }
        }
        AnimatedVisibility(
            visible = showShareCardSheet && hasShareStudioContent,
            enter = slideInVertically(animationSpec = tween(durationMillis = FERRIC_SHEET_MS, easing = FerricPageEasing)) { it / 3 } +
                scaleIn(initialScale = 0.95f, animationSpec = tween(durationMillis = FERRIC_SHEET_MS, easing = FerricPageEasing)) +
                fadeIn(tween(durationMillis = FERRIC_MOTION_MS, easing = FerricPageEasing)),
            exit = slideOutVertically(animationSpec = tween(durationMillis = 360, easing = FerricPageEasing)) { it / 4 } +
                scaleOut(targetScale = 0.965f, animationSpec = tween(durationMillis = 360, easing = FerricPageEasing)) +
                fadeOut(tween(durationMillis = 320, easing = FerricPageEasing)),
        ) {
            ShareCardSheet(
                state = state,
                initialPositionMs = shareCardInitialPosMs,
                initialMode = shareCardInitialMode,
                seedTracks = shareCardSeedTracks,
                seedTitle = shareCardSeedTitle,
                seedCoverUrl = shareCardSeedCoverUrl,
                onExportAudioClipWav = { t, startMs, durMs, outPath ->
                    store.exportTrackAudioClipWav(t, startMs, durMs, outPath)
                },
                onFetchTrackLyrics = { t -> store.fetchTrackLyrics(t) },
                onPauseMainPlayback = {
                    if (store.uiState.value.isPlaying) store.pause()
                },
                onSearchSongs = { query ->
                    store.instantSearchLocal(query)
                    store.searchOnline(query)
                },
                onDismiss = { showShareCardSheet = false },
                onMessage = { msg -> store.postToast(msg) },
            )
        }

        // Layer 3c: Full-Screen Annual Recap ("Ferric Year in Sound")
        AnimatedVisibility(
            visible = showRecapSheet,
            enter = slideInVertically(animationSpec = tween(durationMillis = FERRIC_SHEET_MS, easing = FerricPageEasing)) { it / 3 } +
                scaleIn(initialScale = 0.95f, animationSpec = tween(durationMillis = FERRIC_SHEET_MS, easing = FerricPageEasing)) +
                fadeIn(tween(durationMillis = FERRIC_MOTION_MS, easing = FerricPageEasing)),
            exit = slideOutVertically(animationSpec = tween(durationMillis = 360, easing = FerricPageEasing)) { it / 4 } +
                scaleOut(targetScale = 0.965f, animationSpec = tween(durationMillis = 360, easing = FerricPageEasing)) +
                fadeOut(tween(durationMillis = 320, easing = FerricPageEasing)),
        ) {
            RecapSheet(
                recap = state.annualRecap,
                selectedYear = recapYear,
                isAudioPlaying = state.activeDisplayIsPlaying(),
                audioEnergyProvider = {
                    val bins = store.playbackProgress.value.spectrumBins
                    if (bins.size >= 3) {
                        ((bins[0] + bins[1] + bins[2]) / 3000f).coerceIn(0f, 1f)
                    } else if (state.activeDisplayIsPlaying()) {
                        0.32f
                    } else {
                        0f
                    }
                },
                onSelectYear = { yr ->
                    recapYear = yr
                    store.loadAnnualRecap(yr)
                },
                onSaveTopPlaylist = { yr -> store.createRecapTopPlaylist(yr) },
                onPlayTrack = { stat ->
                    val existing = state.tracks.firstOrNull { it.id == stat.trackId }
                        ?: state.likedTracks.firstOrNull { it.id == stat.trackId }
                        ?: state.recentTracks.firstOrNull { it.id == stat.trackId }
                        ?: state.localTracks.firstOrNull { it.id == stat.trackId }
                    if (existing != null) {
                        store.playQueue(listOf(existing), 0, "Year in Sound")
                    } else {
                        val ytVid = stat.trackId.removePrefix("yt:video:")
                            .takeIf { stat.trackId.startsWith("yt:video:") && it.isNotBlank() }
                        val spId = when {
                            stat.trackId.startsWith("spotify:") -> stat.trackId.removePrefix("spotify:")
                            stat.trackId.startsWith("sp:track:") -> stat.trackId.removePrefix("sp:track:")
                            else -> null
                        }?.takeIf { it.isNotBlank() }
                        val synth = uniffi.ferric_mobile_ffi.FfiTrack(
                            id = stat.trackId,
                            title = stat.title,
                            artist = stat.artist,
                            album = stat.album,
                            durationMs = 0uL,
                            path = null,
                            source = if (spId != null) {
                                uniffi.ferric_mobile_ffi.FfiTrackSource.SPOTIFY
                            } else {
                                uniffi.ferric_mobile_ffi.FfiTrackSource.YOU_TUBE_MUSIC
                            },
                            codec = "OPUS",
                            sampleRate = 48_000u,
                            bitDepth = 16u,
                            bitrateKbps = 160u,
                            spotifyId = spId,
                            youtubeVideoId = ytVid,
                            thumbnailUrl = stat.thumbnailUrl,
                            replayGainDb = 0,
                            liked = false,
                        )
                        store.playQueue(listOf(synth), 0, "Year in Sound")
                    }
                },
                onPlayEra = { era ->
                    val targetId = era.topTrackId
                    val matchedTop = state.annualRecap?.topTracks?.firstOrNull {
                        (targetId.isNotBlank() && it.trackId == targetId) ||
                            (era.topTrackTitle.isNotBlank() && it.title.equals(era.topTrackTitle, ignoreCase = true))
                    }
                    val resolvedTitle = era.topTrackTitle.ifBlank { matchedTop?.title ?: era.topArtist }
                    val resolvedArtist = era.topTrackArtist.ifBlank { matchedTop?.artist ?: era.topArtist }
                    val existing = if (targetId.isNotBlank()) {
                        state.tracks.firstOrNull { it.id == targetId }
                            ?: state.likedTracks.firstOrNull { it.id == targetId }
                            ?: state.recentTracks.firstOrNull { it.id == targetId }
                            ?: state.localTracks.firstOrNull { it.id == targetId }
                    } else {
                        null
                    } ?: (
                        state.tracks.firstOrNull {
                            it.title.equals(resolvedTitle, ignoreCase = true) &&
                                it.artist.equals(resolvedArtist, ignoreCase = true)
                        } ?: state.likedTracks.firstOrNull {
                            it.title.equals(resolvedTitle, ignoreCase = true) &&
                                it.artist.equals(resolvedArtist, ignoreCase = true)
                        } ?: state.recentTracks.firstOrNull {
                            it.title.equals(resolvedTitle, ignoreCase = true) &&
                                it.artist.equals(resolvedArtist, ignoreCase = true)
                        }
                        )
                    if (existing != null) {
                        store.playQueue(listOf(existing), 0, "Year in Sound · ${era.label}")
                    } else if (targetId.isNotBlank() || resolvedTitle.isNotBlank()) {
                        val effId = targetId.ifBlank { matchedTop?.trackId ?: "recap:era:${era.label}" }
                        val ytVid = effId.removePrefix("yt:video:")
                            .takeIf { effId.startsWith("yt:video:") && it.isNotBlank() }
                        val spId = when {
                            effId.startsWith("spotify:") -> effId.removePrefix("spotify:")
                            effId.startsWith("sp:track:") -> effId.removePrefix("sp:track:")
                            else -> null
                        }?.takeIf { it.isNotBlank() }
                        val synth = uniffi.ferric_mobile_ffi.FfiTrack(
                            id = effId,
                            title = resolvedTitle,
                            artist = resolvedArtist,
                            album = matchedTop?.album.orEmpty(),
                            durationMs = 0uL,
                            path = null,
                            source = if (spId != null) {
                                uniffi.ferric_mobile_ffi.FfiTrackSource.SPOTIFY
                            } else {
                                uniffi.ferric_mobile_ffi.FfiTrackSource.YOU_TUBE_MUSIC
                            },
                            codec = "OPUS",
                            sampleRate = 48_000u,
                            bitDepth = 16u,
                            bitrateKbps = 160u,
                            spotifyId = spId,
                            youtubeVideoId = ytVid,
                            thumbnailUrl = era.thumbnailUrl ?: matchedTop?.thumbnailUrl,
                            replayGainDb = 0,
                            liked = false,
                        )
                        store.playQueue(listOf(synth), 0, "Year in Sound · ${era.label}")
                    }
                },
                onSyncHistory = {
                    store.requestHistorySync()
                    store.loadAnnualRecap(recapYear)
                },
                onToast = { msg -> store.postToast(msg) },
                onDismiss = { showRecapSheet = false },
            )
        }

        // Layer 3d: Full-Screen Ferric Social Hub (Friend Activity, Profiles, Blend, Jam, Song Drops)
        AnimatedVisibility(
            visible = showSocialSheet,
            enter = slideInVertically(animationSpec = tween(durationMillis = FERRIC_SHEET_MS, easing = FerricPageEasing)) { it / 3 } +
                scaleIn(initialScale = 0.95f, animationSpec = tween(durationMillis = FERRIC_SHEET_MS, easing = FerricPageEasing)) +
                fadeIn(tween(durationMillis = FERRIC_MOTION_MS, easing = FerricPageEasing)),
            exit = slideOutVertically(animationSpec = tween(durationMillis = 360, easing = FerricPageEasing)) { it / 4 } +
                scaleOut(targetScale = 0.965f, animationSpec = tween(durationMillis = 360, easing = FerricPageEasing)) +
                fadeOut(tween(durationMillis = 320, easing = FerricPageEasing)),
        ) {
            SocialSheet(
                social = socialState,
                currentTrack = state.currentTrack,
                myPlaylists = state.allPlaylists.ifEmpty { state.playlists },
                trimMemoryTick = store.trimMemoryTick,
                customBgImagePath = state.customBgImagePath,
                customBgDim = state.customBgDim,
                customBgBlur = state.customBgBlur,
                customBgScale = state.customBgScale,
                customBgOffsetX = state.customBgOffsetX,
                customBgOffsetY = state.customBgOffsetY,
                mySpotifyUserId = state.accountStatus.spotifyUserId.ifBlank {
                    socialState.myProfile?.profile?.spotifyUserId.orEmpty()
                },
                mySpotifyUserName = state.accountStatus.spotifyUserName,
                myYtmUserName = state.accountStatus.youtubeChannelName,
                activeTabIdx = socialTabIdx,
                onSelectTab = { socialTabIdx = it },
                onRefreshAll = { store.refreshSocialAll() },
                onUpdateProfile = { req -> store.updateSocialProfile(req) },
                onSearchProfiles = { q -> store.searchSocialProfiles(q) },
                onSearchSpotifyUsers = { q -> store.searchSpotifyUsers(q) },
                onLookupSpotifyProfile = { q -> store.lookupSpotifyUserProfile(q) },
                onEnsureSocialPeopleLoaded = { store.ensureSocialPeopleListsLoaded() },
                onOpenProfile = { handle -> store.openSocialProfile(handle) },
                onClearSelectedProfile = { store.clearSelectedSocialProfile() },
                onToggleFollow = { handle, follow -> store.toggleSocialFollow(handle, follow) },
                onToggleSpotifyFollow = { uid, follow -> store.toggleSpotifyFollowUser(uid, follow) },
                onLoadFollowList = { handle, followers, title, fromDiscover ->
                    store.loadSocialFollowList(handle, followers, title, fromDiscover)
                },
                onCloseFollowList = { store.closeSocialFollowList() },
                onPublishPlaylist = { pid -> store.publishPlaylistToSocial(pid) },
                onPreviewLocalPlaylist = { pid ->
                    launchSocialPreview(pid) { store.openPlaylistDetail(pid) }
                },
                onPreviewSharedPlaylist = { pid ->
                    val cleanPid = pid.removePrefix("social:playlist:")
                    val targetId = "social:playlist:$cleanPid"
                    launchSocialPreview(targetId) {
                        store.openBrowseDetail(targetId, FfiCardKind.PLAYLIST)
                    }
                },
                onSaveSharedPlaylist = { pid -> store.saveSocialSharedPlaylist(pid) },
                onPreviewSpotifyPlaylist = { pid ->
                    val cleanPid = pid.removePrefix("sp:playlist:").removePrefix("spotify:playlist:")
                    val targetId = "sp:playlist:$cleanPid"
                    launchSocialPreview(targetId) {
                        store.openBrowseDetail(targetId, FfiCardKind.PLAYLIST)
                    }
                },
                onFollowAndImportSpotifyPlaylist = { pid -> store.followAndImportSpotifyPlaylist(pid) },
                onCreateBlend = { handle -> store.createSocialBlend(handle) },
                onClearBlend = { store.clearSocialBlend() },
                onSaveBlendPlaylist = { blend -> store.saveSocialBlendPlaylist(blend) },
                onPlaySharedTracks = { tracks, idx, ctx, seekMs ->
                    store.playSocialSharedTracks(tracks, idx, ctx, seekMs)
                },
                onSendMessage = { req -> store.sendSocialMessage(req) },
                onRefreshInboxAndThread = { store.refreshSocialInboxAndThreadSilent() },
                onOpenDmThread = { handle -> store.openSocialDmThread(handle) },
                onOpenGroupThread = { gid -> store.openSocialGroupThread(gid) },
                onCloseActiveThread = { store.closeSocialActiveThread() },
                onActOnThread = { handle, decision -> store.actOnSocialThread(handle, decision) },
                onReactToMessage = { msgId, isGrp, key -> store.reactToSocialMessage(msgId, isGrp, key) },
                onCreateGroup = { name, members -> store.createSocialGroup(name, members) },
                onRenameGroup = { gid, name -> store.renameSocialGroup(gid, name) },
                onAddGroupMember = { gid, handle -> store.addSocialGroupMember(gid, handle) },
                onRemoveGroupMember = { gid, handle -> store.removeSocialGroupMember(gid, handle) },
                onLeaveGroup = { gid -> store.leaveSocialGroup(gid) },
                onDeleteGroup = { gid -> store.deleteSocialGroup(gid) },
                onEditMessage = { mid, isGrp, body -> store.editSocialMessage(mid, isGrp, body) },
                onDeleteMessage = { mid, isGrp -> store.deleteSocialMessage(mid, isGrp) },
                onUnpublishPlaylist = { pid -> store.unpublishSocialPlaylist(pid) },
                onRemoveFollower = { handle -> store.removeSocialFollower(handle) },
                onRemoveFromJamQueue = { idx -> store.removeFromSocialJamQueue(idx) },
                onLoadFriendsList = { handle, title, fromDiscover ->
                    store.loadSocialFriendsList(handle, title, fromDiscover)
                },
                onLoadSpotifyFollowList = { followers, targetUid, title ->
                    store.loadSpotifyFollowList(followers, targetUid, title)
                },
                onRefreshLivePresenceSilent = { tab, initial ->
                    store.refreshSocialLivePresenceSilent(tab, initial)
                },
                onCreateJam = { name, guestCtrl -> store.createSocialJam(name, guestCtrl) },
                onJoinJam = { code -> store.joinSocialJam(code) },
                onRefreshJam = { store.refreshSocialJam() },
                onSyncJamPush = { guestCtrl -> store.syncSocialJamPush(guestCtrl) },
                onAddCurrentToJamQueue = { store.addCurrentToSocialJamQueue() },
                onLeaveJam = { store.leaveSocialJam() },
                onCopyJamCode = { code -> copyToClipboard("Ferric Jam Code", code, sensitive = false) },
                onToast = { msg -> store.postToast(msg) },
                onDismiss = { showSocialSheet = false },
            )
        }

        // Layer 3e: Full-Screen Interactive Custom Background Framing Editor (Pinch-to-Zoom + Drag-to-Pan)
        val framingBgPath = state.customBgImagePath
        AnimatedVisibility(
            visible = showBgFramingEditor && !framingBgPath.isNullOrBlank(),
            enter = fadeIn(tween(durationMillis = 220, easing = FerricEaseOut)),
            exit = fadeOut(tween(durationMillis = 180, easing = FerricEaseOut)),
        ) {
            if (!framingBgPath.isNullOrBlank()) {
                var editScale by remember(framingBgPath) { mutableFloatStateOf(state.customBgScale.coerceIn(0.5f, 3.0f)) }
                var editOffX by remember(framingBgPath) { mutableFloatStateOf(state.customBgOffsetX.coerceIn(-1.0f, 1.0f)) }
                var editOffY by remember(framingBgPath) { mutableFloatStateOf(state.customBgOffsetY.coerceIn(-1.0f, 1.0f)) }
                var editorSize by remember { mutableStateOf(IntSize.Zero) }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .onSizeChanged { editorSize = it }
                        .pointerInput(framingBgPath) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (editScale * zoom).coerceIn(0.5f, 3.0f)
                                val w = editorSize.width.toFloat().coerceAtLeast(1f)
                                val h = editorSize.height.toFloat().coerceAtLeast(1f)
                                val dx = pan.x / (w * 0.45f)
                                val dy = pan.y / (h * 0.45f)
                                editScale = nextScale
                                editOffX = (editOffX + dx).coerceIn(-1.0f, 1.0f)
                                editOffY = (editOffY + dy).coerceIn(-1.0f, 1.0f)
                                store.setCustomBackgroundStyle(
                                    dim = state.customBgDim,
                                    blur = state.customBgBlur,
                                    scale = editScale,
                                    offsetX = editOffX,
                                    offsetY = editOffY,
                                    persist = false,
                                )
                            }
                        },
                ) {
                    FerricCustomPhotoBackdrop(
                        imagePath = framingBgPath,
                        dim = state.customBgDim,
                        blur = state.customBgBlur,
                        scale = editScale,
                        offsetX = editOffX,
                        offsetY = editOffY,
                        isLight = palette.isLight,
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(top = 18.dp, start = 20.dp, end = 20.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0xB80E121B))
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(
                            text = String.format(
                                java.util.Locale.US,
                                "Pinch to zoom · Drag to position · %.2fx",
                                editScale,
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 22.dp)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0xC4141824))
                                .clickable {
                                    editScale = 1.0f
                                    editOffX = 0.0f
                                    editOffY = 0.0f
                                    store.setCustomBackgroundStyle(
                                        dim = state.customBgDim,
                                        blur = state.customBgBlur,
                                        scale = 1.0f,
                                        offsetX = 0.0f,
                                        offsetY = 0.0f,
                                        persist = false,
                                    )
                                }
                                .padding(vertical = 13.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Reset", style = MaterialTheme.typography.titleSmall, color = Color.White)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1.4f)
                                .clip(RoundedCornerShape(999.dp))
                                .background(palette.accent)
                                .clickable {
                                    store.setCustomBackgroundStyle(
                                        dim = state.customBgDim,
                                        blur = state.customBgBlur,
                                        scale = editScale,
                                        offsetX = editOffX,
                                        offsetY = editOffY,
                                        persist = true,
                                    )
                                    showBgFramingEditor = false
                                    showThemeSheet = true
                                }
                                .padding(vertical = 13.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Done", style = MaterialTheme.typography.titleSmall, color = palette.onAccent)
                        }
                    }
                }
            }
        }

        // Layer 4: In-Window Optical Liquid Glass Sheet Portal matching Home Pill optics
        val activeSheetBackdrop = when {
            showFullPlayer && fullPlayerBackdrop.hasRecorded -> fullPlayerBackdrop
            sheetBackdrop.hasRecorded -> sheetBackdrop
            !showFullPlayer && backdropState.hasRecorded -> backdropState
            else -> sheetBackdrop
        }
        FerricSheetPortalOverlay(
            host = sheetHost,
            sheetBackdrop = activeSheetBackdrop,
        )
        } // end popupSceneBackdrop capture host

        // Layer 4b: Non-interactive seasonal ambient particles mounted ABOVE sheets and OUTSIDE all
        // ferricBackdropSource containers so Liquid Glass FBOs never invalidate while snow/petals
        // keep falling & settling along open card/sheet top rims (EQ, Connect, Queue, Theme Studio).
        val seasonalPaused = showShareCardSheet ||
            showRecapSheet ||
            showLaunchSplash
        var hadOverlay by remember { mutableStateOf(false) }
        var overlayExiting by remember { mutableStateOf(false) }
        LaunchedEffect(showFullPlayer, showSocialSheet) {
            val active = showFullPlayer || showSocialSheet
            if (active) {
                hadOverlay = true
                overlayExiting = false
            } else if (hadOverlay) {
                overlayExiting = true
                delay(320L)
                overlayExiting = false
            }
        }
        val allowedSeasonalLedges = remember(
            showFullPlayer,
            showSocialSheet,
            overlayExiting,
            hasActiveSheets,
            state.activeDetail != null,
            activeTab,
        ) {
            val baseLedges = when {
                showSocialSheet || overlayExiting -> emptySet()
                showFullPlayer -> setOf("fp_mode_pill", "fp_artwork")
                state.activeDetail != null -> setOf("mini_player", "nav_pill")
                activeTab == FerricTab.HOME -> setOf("home_recent_pill", "mini_player", "nav_pill")
                activeTab == FerricTab.SEARCH -> setOf("search_pill", "mini_player", "nav_pill")
                else -> setOf("mini_player", "nav_pill")
            }
            if (hasActiveSheets) baseLedges + "sheet_card" else baseLedges
        }
        SeasonalAmbientOverlay(
            effectSetting = state.themeConfig?.ambientEffect,
            intensity = state.themeConfig?.ambientIntensity ?: 0.65f,
            speed = state.themeConfig?.ambientSpeed ?: 1.0f,
            isLightSurface = palette.isLight,
            accentColor = palette.accent,
            allowedLedgeIds = allowedSeasonalLedges,
            paused = seasonalPaused,
        )

        // Layer 5: Top-most optical Liquid Glass Dialog/Menu portal, Toasts & Update Popup
        val activePopupBackdrop = when {
            popupSceneBackdrop.hasRecorded -> popupSceneBackdrop
            showFullPlayer && fullPlayerBackdrop.hasRecorded -> fullPlayerBackdrop
            hasActiveSheets && sheetBackdrop.hasRecorded -> sheetBackdrop
            !showFullPlayer && backdropState.hasRecorded -> backdropState
            else -> null
        }

        FerricDialogPortalOverlay(
            host = dialogHost,
            backdrop = activePopupBackdrop,
        )

        val hasActiveTrackForDock = !state.miniPlayerDismissed && (
            state.currentTrack != null ||
                (!state.connectState.isLocalActiveSpeaker && state.connectState.peers.any { it.connected })
            )
        val snackBottomPad = when {
            showRecapSheet || showSocialSheet || showShareCardSheet -> 88.dp
            showFullPlayer || hasActiveSheets -> 24.dp
            dockCollapsed && hasActiveTrackForDock -> 84.dp
            dockCollapsed -> 82.dp
            hasActiveTrackForDock -> 158.dp
            else -> 88.dp
        }
        CompositionLocalProvider(LocalBackdropState provides activePopupBackdrop) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = snackBottomPad, start = 16.dp, end = 16.dp),
            ) { data ->
                FerricSnackbar(snackbarData = data)
            }
        }

        // Layer 5.5: Theme-synced startup update notification overlay
        AnimatedVisibility(
            visible = !showLaunchSplash && state.startupUpdatePopup != null,
            enter = fadeIn(tween(durationMillis = FERRIC_MOTION_MS, easing = FerricEaseOut)) +
                scaleIn(initialScale = 0.94f, animationSpec = tween(durationMillis = FERRIC_MOTION_MS, easing = FerricEaseOut)),
            exit = fadeOut(tween(durationMillis = 180, easing = FerricEaseOut)) +
                scaleOut(targetScale = 0.96f, animationSpec = tween(durationMillis = 180, easing = FerricEaseOut)),
        ) {
            val updateOutcome = state.startupUpdatePopup
            if (updateOutcome != null) {
                CompositionLocalProvider(LocalBackdropState provides activePopupBackdrop) {
                    FerricUpdateDialogOverlay(
                        outcome = updateOutcome,
                        installState = state.updateInstallState,
                        onStartUpdate = { tag -> store.startInAppUpdate(tag) },
                        onInstallReady = { tag, apkPath -> launchVerifiedApkInstall(tag, apkPath) },
                        onCancelDownload = { store.cancelInAppUpdate() },
                        onOpenReleaseFallback = { url ->
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(intent) }
                                .onFailure { store.postToast("Could not open release page") }
                            store.dismissStartupUpdatePopup()
                        },
                        onLater = { store.dismissStartupUpdatePopup() },
                        onSkipVersion = { tag -> store.skipUpdateVersion(tag) },
                    )
                }
            }
        }
    }

    if (showQueueSheet) {
        QueueSheet(
            state = state,
            progressFlow = store.playbackProgress,
            onDismiss = { showQueueSheet = false },
            onSeek = { pos -> store.seekTo(pos) },
            onToggleShuffle = { store.toggleShuffle() },
            onCycleRepeat = { store.cycleRepeat() },
            onJumpHistory = { idx -> store.jumpToQueueHistory(idx) },
            onJumpUpcoming = { idx -> store.jumpToUpcoming(idx) },
            onMoveUp = { idx -> store.moveQueueItemUp(idx) },
            onMoveDown = { idx -> store.moveQueueItemDown(idx) },
            onRemove = { idx -> store.removeQueueItem(idx) },
            onClearUpNext = { store.clearUpNext() },
            onSaveQueue = { name -> store.saveQueueAsPlaylist(name) },
            onCopyQueue = {
                store.buildQueueShareText { txt -> copyToClipboard("Ferric Queue", txt) }
            },
            onRefreshQueue = { store.refreshQueueUpNext() },
            onLoadMoreQueue = { manual -> store.extendQueueUpNext(manual = manual) },
        )
    }

    if (showAccountsSheet) {
        AccountsSheet(
            status = state.accountStatus,
            onDismiss = { showAccountsSheet = false },
            onSignInSpotify = {
                showAccountsSheet = false
                onLaunchWebLogin(WebLoginTarget.SPOTIFY)
            },
            onSyncSpotify = { store.syncSpotify() },
            onLogoutSpotify = { store.logoutSpotify() },
            onSignInYtm = {
                showAccountsSheet = false
                onLaunchWebLogin(WebLoginTarget.YOUTUBE_MUSIC)
            },
            onSyncYtm = { store.syncYtm() },
            onLogoutYtm = { store.logoutYtm() },
            onSyncSubsonic = { url, user, pass -> store.syncSubsonic(url, user, pass) },
            onLogoutSubsonic = { store.logoutSubsonic() },
        )
    }

    if (showConnectSheet) {
        ConnectSheet(
            state = state,
            onDismiss = { showConnectSheet = false },
            onSheetVisibilityChanged = { open -> store.setConnectSheetOpen(open) },
            onSetConnectEnabled = { enabled -> store.setConnectEnabled(enabled) },
            onSwitchSpeaker = { id -> store.switchConnectSpeaker(id) },
            onSetVolume = { id, vol -> store.setConnectVolume(id, vol, persist = true) },
            onPreviewVolume = { id, vol -> store.setConnectVolume(id, vol, persist = false) },
            onOpenSystemOutputSwitcher = onOpenOutputSwitcher,
            onLoadQrCode = { regen -> store.loadConnectQrCode(regen) },
            onCopyPairingUri = { uri ->
                copyToClipboard("Ferric Connect URI", uri, sensitive = true)
            },
            onScanQrCode = onScanConnectQr,
            onPairWithUri = { uri -> store.pairConnectQrUri(uri) },
            onApprovePeer = { id -> store.approveConnectPeer(id) },
            onDenyPeer = { id -> store.denyConnectPeer(id) },
            onRevokeTrustedDevice = { id -> store.revokeTrustedDevice(id) },
        )
    }

    if (showEqSheet) {
        EqualizerSheet(
            eqConfig = state.eqConfig,
            eqPresets = state.eqPresets,
            autoEqProfiles = state.autoEqProfiles,
            dspSettings = state.dspSettings,
            activeOutputRoute = state.activeOutputRoute,
            onDismiss = { showEqSheet = false },
            onUpdateEq = { eq -> store.updateEq(eq) },
            onApplyPreset = { name -> store.applyEqPreset(name) },
            onSearchAutoEq = { q -> store.searchAutoEq(q) },
            onApplyAutoEq = { name -> store.applyAutoEqProfile(name) },
            onImportApo = {
                (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                importApoLauncher.launch(arrayOf("text/plain", "*/*"))
            },
            onExportApo = {
                store.exportEqApo { apo ->
                    store.setPendingExportText(apo)
                    (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                    runCatching { exportDocLauncher.launch("ferric-eq.txt") }
                        .onFailure { store.postToast("Could not open file saver") }
                }
            },
            onUpdateDsp = { dsp -> store.updateDsp(dsp) },
            onOpenOutputSwitcher = onOpenOutputSwitcher,
        )
    }

    if (showThemeSheet) {
        ThemeStudioSheet(
            themeConfig = state.themeConfig,
            customBgImagePath = state.customBgImagePath,
            customBgDim = state.customBgDim,
            customBgBlur = state.customBgBlur,
            customBgScale = state.customBgScale,
            customBgOffsetX = state.customBgOffsetX,
            customBgOffsetY = state.customBgOffsetY,
            onPickCustomBgPhoto = { uri -> store.setCustomBackgroundPhoto(uri) },
            onClearCustomBgPhoto = { store.clearCustomBackgroundPhoto() },
            onOpenCustomBgFraming = {
                showThemeSheet = false
                showBgFramingEditor = true
            },
            onPreviewCustomBgStyle = { dim, blur, sc, ox, oy ->
                store.setCustomBackgroundStyle(dim, blur, sc, ox, oy, persist = false)
            },
            onUpdateCustomBgStyle = { dim, blur, sc, ox, oy ->
                store.setCustomBackgroundStyle(dim, blur, sc, ox, oy, persist = true)
            },
            onDismiss = { showThemeSheet = false },
            onApplyPreset = { name -> store.applyThemePreset(name) },
            onUpdateTheme = { theme -> store.updateTheme(theme) },
            onPreviewTheme = { theme -> store.previewTheme(theme) },
            onImportThemeJson = {
                (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                importThemeLauncher.launch(arrayOf("application/json", "*/*"))
            },
            onExportThemeJson = {
                store.exportThemeJson { json ->
                    store.setPendingExportText(json)
                    (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                    runCatching { exportDocLauncher.launch("ferric-android.ferric-theme.json") }
                        .onFailure { store.postToast("Could not open file saver") }
                }
            },
        )
    }

    if (showSettingsSheet) {
        SettingsSheet(
            state = state,
            onRefreshStorageAndStats = { store.refreshStorageAndStats() },
            onDismiss = { showSettingsSheet = false },
            onOpenAccounts = { showAccountsSheet = true },
            onOpenConnect = { showConnectSheet = true },
            onOpenThemeStudio = { showThemeSheet = true },
            onOpenEqualizer = { showEqSheet = true },
            onOpenOutputSwitcher = onOpenOutputSwitcher,
            onOpenStats = { showStatsSheet = true },
            onScanLocalMusic = {
                val hasPerm = ContextCompat.checkSelfPermission(
                    context,
                    audioPermission,
                ) == PackageManager.PERMISSION_GRANTED
                if (hasPerm) {
                    store.scanDeviceMediaStore()
                } else {
                    (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                    audioPermissionLauncher.launch(audioPermission)
                }
            },
            onPickSafFolder = {
                (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                safFolderLauncher.launch(null)
            },
            onClearAudioCache = { store.clearAudioCache() },
            onClearArtworkCache = { store.clearArtworkCache() },
            onDeleteAllOffline = { store.deleteAllOfflineDownloads() },
        )
    }

    if (showAboutSheet) {
        AboutSheet(
            state = state,
            onCheckForUpdates = { callback -> store.checkForUpdates(callback) },
            onStartInAppUpdate = { tag -> store.startInAppUpdate(tag) },
            onInstallReadyUpdate = { tag, apkPath -> launchVerifiedApkInstall(tag, apkPath) },
            onCancelInAppUpdate = { store.cancelInAppUpdate() },
            onToggleAutoCheckUpdates = { enabled -> store.setAutoCheckUpdates(enabled) },
            onMessage = { msg -> store.postToast(msg) },
            onDismiss = { showAboutSheet = false },
        )
    }

    if (showStatsSheet) {
        StatsSheet(
            stats = state.listeningStats,
            onRefresh = { store.refreshStorageAndStats() },
            onOpenRecap = {
                store.loadAnnualRecap(recapYear)
                showRecapSheet = true
            },
            onSyncHistory = { store.requestHistorySync() },
            onExportHistoryBackup = {
                store.exportPlayHistoryBackupJson { json ->
                    store.setPendingExportText(json)
                    (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                    runCatching { exportDocLauncher.launch("ferric-listening.ferric-history.json") }
                        .onFailure { store.postToast("Could not open file saver") }
                }
            },
            onImportHistoryBackup = {
                (context.applicationContext as? FerricApp)?.suppressNextResumeSplash()
                runCatching { importHistoryLauncher.launch(arrayOf("application/json", "*/*")) }
                    .onFailure { store.postToast("Could not open file picker") }
            },
            onCelebrateUnlockedStreak = { days -> store.celebrateUnlockedStreak(days) },
            onLockedStreakMilestone = {},
            onDismiss = { showStatsSheet = false },
        )
    }

    pendingTrackForPlaylist?.let { track ->
        AddToPlaylistDialog(
            track = track,
            playlists = state.playlists,
            onDismiss = { pendingTrackForPlaylist = null },
            onSelectPlaylist = { plId ->
                store.addTrackToPlaylist(plId, track)
                pendingTrackForPlaylist = null
            },
            onCreateNewPlaylist = {
                pendingTrackForNewPlaylist = track
                pendingTrackForPlaylist = null
                newPlaylistName = ""
                showCreatePlaylistDialog = true
            },
        )
    }

    if (showCreatePlaylistDialog) {
        val pendingTrack = pendingTrackForNewPlaylist
        FerricAlertDialog(
            onDismissRequest = {
                showCreatePlaylistDialog = false
                pendingTrackForNewPlaylist = null
            },
            title = { Text("New Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        singleLine = true,
                        label = { Text("Playlist name") },
                    )
                    if (pendingTrack != null) {
                        Text(
                            text = "Will add: ${pendingTrack.title}",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (newPlaylistName.isNotBlank()) {
                            store.createPlaylist(
                                name = newPlaylistName.trim(),
                                initialTrack = pendingTrack,
                            )
                            pendingTrackForNewPlaylist = null
                            showCreatePlaylistDialog = false
                        }
                    },
                ) { Text("Create", color = palette.accent) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingTrackForNewPlaylist = null
                        showCreatePlaylistDialog = false
                    },
                ) {
                    Text("Cancel", color = palette.textSecondary)
                }
            },
        )
    }

    StreakCelebrationOverlay(
        visible = state.streakCelebrationDays > 0,
        streakDays = state.streakCelebrationDays,
        previousStreak = state.streakCelebrationPrevDays,
        isPreview = state.streakCelebrationIsPreview,
        onDismiss = { store.dismissStreakCelebration() },
    )
    }
}

@Composable
private fun MainStaticBackdropLayer(
    bgBackdropState: FerricBackdropState,
    enabled: Boolean,
    freezeCapture: Boolean,
    customBgPath: String?,
    customBgDim: Float,
    customBgBlur: Float,
    customBgScale: Float,
    customBgOffsetX: Float,
    customBgOffsetY: Float,
    coverShade: CoverShadeColors,
    baseCanvas: Color,
    isLiquidGlass: Boolean,
    isLight: Boolean,
    onLoaded: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .ferricBackdropSource(
                backdrop = bgBackdropState,
                enabled = enabled,
                freezeCapture = freezeCapture,
            ),
    ) {
        if (!customBgPath.isNullOrBlank()) {
            FerricCustomPhotoBackdrop(
                imagePath = customBgPath,
                dim = customBgDim,
                blur = customBgBlur,
                scale = customBgScale,
                offsetX = customBgOffsetX,
                offsetY = customBgOffsetY,
                isLight = isLight,
                onLoaded = onLoaded,
            )
        } else if (isLiquidGlass) {
            AuroraBackdrop(
                colors = coverShade,
                baseCanvas = baseCanvas,
                isPlaying = false,
                intensity = 0.86f,
            )
        }
    }
}

fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1_000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}
