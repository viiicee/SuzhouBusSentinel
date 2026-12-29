package com.suzhou.bussentinel.ui

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import com.suzhou.bussentinel.overlay.FloatingPillController
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import com.suzhou.bussentinel.rear.RearDisplays
import com.suzhou.bussentinel.ui.screens.*
import com.suzhou.bussentinel.ui.theme.SentinelTheme
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.collectLatest

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    // Quickstep may keep the foreground window live during Overview, even for an
    // excluded task. Conceal only that preview, preserving the activity and its draft.
    private var topResumed = false

    private fun updatePreviewPrivacy(focused: Boolean) {
        val preview = !focused && !topResumed && lifecycle.currentState == Lifecycle.State.RESUMED &&
            !isInMultiWindowMode && RearDisplays.visible.value == null
        val opacity = if (preview) 0f else 1f
        if (window.attributes.alpha != opacity) window.attributes = window.attributes.apply { alpha = opacity }
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topResumed = isTopResumedActivity
        updatePreviewPrivacy(hasWindowFocus())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        updatePreviewPrivacy(hasFocus)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // An existing task restored after an in-place upgrade can still have the old flags.
        runCatching {
            getSystemService(ActivityManager::class.java).appTasks.firstOrNull { task ->
                val info = task.taskInfo
                info.taskId == taskId && info.baseIntent.component?.packageName == packageName &&
                    info.baseIntent.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS == 0
            }?.setExcludeFromRecents(true)
        }
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        setContent { SentinelTheme { Root() } }
    }

    @Composable
    private fun Root() {
        val guideState = rememberSaveableStateHolder()
        val prefs by model.preferences.collectAsStateWithLifecycle()
        val home by model.home.collectAsStateWithLifecycle()
        val rules = home?.rules.orEmpty()
        var permissions by remember(rules) { mutableStateOf(permissionStatus(this, rules)) }
        val needed = if (prefs.islandEnabled) permissions else permissions - PermissionKind.OVERLAY
        var rear by remember { mutableStateOf(RearDisplays.find(this@MainActivity)) }
        val snack = remember { SnackbarHostState() }
        var requested by remember { mutableStateOf(false) }
        val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            permissions = permissionStatus(this, rules)
            if (!it) model.notices.trySend("通知未开启，可在系统设置中允许锁屏卡片和强提醒")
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
                        Page.PICK -> StationRoutePickerScreen(model)
                        Page.EDIT -> SubscriptionEditorScreen(model, prefs.islandEnabled)
                        Page.PERMISSIONS -> PermissionCheckScreen(model, needed, rear) { permission ->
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
    }
}
