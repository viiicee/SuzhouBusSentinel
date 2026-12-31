package com.suzhou.bussentinel.ui

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import com.suzhou.bussentinel.R
import com.suzhou.bussentinel.data.AppReleaseInfo
import com.suzhou.bussentinel.data.AppUpdateChecker
import com.suzhou.bussentinel.data.local.UserPrefs
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.overlay.FloatingPillController
import com.suzhou.bussentinel.rear.RearDisplays
import com.suzhou.bussentinel.ui.screens.*
import com.suzhou.bussentinel.ui.theme.SentinelTheme
import com.suzhou.bussentinel.ui.theme.TransitBlue
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.receiveAsFlow

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    // An excluded, still-resumed task can be displayed live by the launcher during
    // Overview. Draw a non-interactive cover only for that transition. Never make
    // the window or its content view transparent, remove it or close the activity.
    private var lostTop by mutableStateOf(false)

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        lostTop = !isTopResumedActivity
    }

    override fun onResume() {
        super.onResume()
        lostTop = false
    }

    override fun onStop() {
        // A vendor cleanup may dispose of the process before onTaskRemoved is delivered.
        if (!isChangingConfigurations) graph.runningMonitorToken?.let { token ->
            graph.scope.launch { graph.repository.checkAfterLeaving(token) }
        }
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        lostTop = false
        handleOpenMapIntent(intent)
    }

    private fun handleOpenMapIntent(intent: Intent?) {
        val subscriptionId = intent?.getLongExtra(EXTRA_OPEN_MAP_SUBSCRIPTION_ID, 0L) ?: 0L
        if (subscriptionId > 0L) {
            intent?.removeExtra(EXTRA_OPEN_MAP_SUBSCRIPTION_ID)
            model.openMap(subscriptionId)
        }
    }

    override fun onUserInteraction() {
        lostTop = false
        super.onUserInteraction()
    }

    @Composable
    private fun inLiveOverview(dialogs: List<WindowInfo>): Boolean {
        val window = LocalWindowInfo.current
        fun appFocused() = window.isWindowFocused || dialogs.any { it.isWindowFocused }
        // On Android 17 Quickstep can take input while both activities remain top-resumed.
        // Ignore initial launch and transfers to our own dialog or time picker.
        if (Build.VERSION.SDK_INT >= 37) {
            LaunchedEffect(window, dialogs) {
                snapshotFlow { appFocused() }.dropWhile { !it }.collect { lostTop = !it }
            }
        }
        if (!lostTop || appFocused() || isInMultiWindowMode) return false
        val state by lifecycle.currentStateAsState()
        val rear by RearDisplays.visible.collectAsState()
        return state == Lifecycle.State.RESUMED && rear == null
    }

    @Composable
    private fun BoxScope.OverviewPrivacy() {
        Box(Modifier.matchParentSize().testTag("overview-privacy")
            .background(MaterialTheme.colorScheme.background), Alignment.Center) {
            Box(Modifier.size(64.dp).background(TransitBlue, RoundedCornerShape(19.dp)), Alignment.Center) {
                Icon(painterResource(R.drawable.ic_bus_status), null, Modifier.size(42.dp), Color.White)
            }
        }
    }

    private fun applyRecentsPreference(hidden: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!hidden)
        // Only change this window's task. The rear display must always remain excluded.
        runCatching {
            getSystemService(ActivityManager::class.java).appTasks.firstOrNull { task ->
                val info = task.taskInfo
                info.taskId == taskId && info.baseIntent.component?.packageName == packageName &&
                    (info.baseIntent.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS != 0) != hidden
            }?.setExcludeFromRecents(hidden)
        }.onFailure {
            model.notices.trySend("系统未能修改最近任务显示，请重新打开应用再试")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        handleOpenMapIntent(intent)
        setContent {
            SentinelTheme {
                val dialogs = remember { mutableStateListOf<WindowInfo>() }
                val settings by model.preferences.collectAsStateWithLifecycle()
                val hidden = settings.hideFromRecents
                LifecycleResumeEffect(hidden) {
                    applyRecentsPreference(hidden)
                    onPauseOrDispose { }
                }
                val preview = hidden && inLiveOverview(dialogs)
                CompositionLocalProvider(
                    LocalDialogWindows provides dialogs,
                    LocalLiveOverview provides preview,
                ) {
                    Box(Modifier.fillMaxSize()) {
                        Root(settings)
                        if (preview) OverviewPrivacy()
                    }
                }
            }
        }
    }

    @Composable
    private fun Root(prefs: UserPrefs) {
        val guideState = rememberSaveableStateHolder()
        val home by model.home.collectAsStateWithLifecycle()
        val rules = home?.rules.orEmpty()
        var permissions by remember(rules) { mutableStateOf(permissionStatus(this, rules)) }
        val needed = if (prefs.islandEnabled) permissions else permissions - PermissionKind.OVERLAY
        var rear by remember { mutableStateOf(RearDisplays.find(this@MainActivity)) }
        val snack = remember { SnackbarHostState() }
        var requested by remember { mutableStateOf(false) }
        val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            permissions = permissionStatus(this, rules)
            if (!it) model.notices.trySend("通知卡片未开启，提示音和振动仍可使用")
        }

        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            permissions = permissionStatus(this, rules)
            rear = RearDisplays.find(this@MainActivity)
            model.refreshSchedule()
        }
        DisposableEffect(Unit) {
            val manager = getSystemService(DisplayManager::class.java)
            val listener = object : DisplayManager.DisplayListener {
                private fun scan() { rear = RearDisplays.find(this@MainActivity) }
                override fun onDisplayAdded(displayId: Int) = scan()
                override fun onDisplayRemoved(displayId: Int) = scan()
                override fun onDisplayChanged(displayId: Int) { if (displayId != 0) scan() }
            }
            manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
            onDispose { manager.unregisterDisplayListener(listener) }
        }
        LaunchedEffect(model.page) {
            if (model.page != Page.HOME) snack.currentSnackbarData?.dismiss()
        }
        LaunchedEffect(Unit) {
            model.checkUpdateOnStartup(AppUpdateChecker.currentVersionName(this@MainActivity))
            model.notices.receiveAsFlow().collectLatest { snack.showSnackbar(it) }
        }
        BackHandler(enabled = model.page != Page.HOME, onBack = model::back)
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentWindowInsets = WindowInsets.safeDrawing,
            // Reserve space for feedback so a conflict cannot cover a card's action row.
            bottomBar = { SnackbarHost(snack, Modifier.navigationBarsPadding()) }
        ) { insets ->
            val occupied by FloatingPillController.occupiedTopPx.collectAsStateWithLifecycle()
            val space = with(LocalDensity.current) {
                (occupied.toDp() - insets.calculateTopPadding()).coerceAtLeast(0.dp)
            }
            Box(Modifier.fillMaxSize().padding(insets).padding(top = space), contentAlignment = Alignment.TopCenter) {
                AnimatedContent(targetState = model.page,
                    modifier = Modifier.widthIn(max = 648.dp).fillMaxSize(),
                    transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(90)) },
                    label = "页面切换") { page ->
                    when (page) {
                        Page.HOME -> HomeScreen(model, needed, rear, prefs)
                        Page.GUIDE -> guideState.SaveableStateProvider("usage") {
                            UsageGuideScreen(model, needed, prefs)
                        }
                        Page.LIVE -> LiveLookupScreen(model, rules)
                        Page.MAP -> RouteMapScreen(model, prefs)
                        Page.PICK -> StationRoutePickerScreen(model)
                        Page.EDIT -> SubscriptionEditorScreen(model, prefs.islandEnabled)
                        Page.PERMISSIONS -> PermissionCheckScreen(model, needed, rear, prefs) { permission ->
                            if (permission == PermissionKind.NOTIFICATION && Build.VERSION.SDK_INT >= 33 &&
                                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) !=
                                PackageManager.PERMISSION_GRANTED && (!requested ||
                                shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
                                requested = true
                                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                openPermission(this@MainActivity, permission)
                            }
                        }
                        Page.ISLAND -> IslandSettingsScreen(model, prefs, home,
                            permissions[PermissionKind.OVERLAY] == true)
                        Page.REAR -> RearSettingsScreen(model, prefs, home, rear) {
                            rear = RearDisplays.find(this@MainActivity)
                        }
                    }
                }
            }
        }
        model.availableUpdate?.let { info ->
            StartupUpdateDialog(
                info = info,
                onDismiss = model::dismissUpdateDialog,
                onIgnore = { model.ignoreUpdateVersion(info.versionName) },
                onNotice = { model.notices.trySend(it) },
            )
        }
    }

    companion object {
        const val EXTRA_OPEN_MAP_SUBSCRIPTION_ID = "com.suzhou.bussentinel.OPEN_MAP_SUBSCRIPTION_ID"

        fun openMapIntent(context: android.content.Context, subscriptionId: Long): Intent =
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_OPEN_MAP_SUBSCRIPTION_ID, subscriptionId)
            }
    }
}
