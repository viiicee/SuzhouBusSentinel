package com.suzhou.bussentinel.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.*
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import android.widget.ImageButton
import android.util.TypedValue
import android.widget.TextView
import androidx.core.view.isVisible
import com.suzhou.bussentinel.R
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.data.local.UserPrefs
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.model.BusArrivalStatus.*
import com.suzhou.bussentinel.domain.model.ageText
import com.suzhou.bussentinel.domain.model.shortRoute
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.ui.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The primary-display camera anchor and the movable pill are mutually exclusive.
 * Coordinates stored for the movable pill stay relative to the safe area below the status bar.
 */
class FloatingPillController(
    service: Context, private val scope: CoroutineScope,
    private val onRefresh: () -> Unit, private val onDismiss: () -> Unit,
) {
    private val displays = service.getSystemService(DisplayManager::class.java)
    private val primary = requireNotNull(displays.getDisplay(Display.DEFAULT_DISPLAY))
    private val context = service.createDisplayContext(primary).let {
        if (Build.VERSION.SDK_INT >= 30) it.createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        else it
    }
    private val manager = context.getSystemService(WindowManager::class.java)
    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) draw()
        }
    }
    private val store = context.graph.prefs
    private val density get() = context.resources.displayMetrics.density
    private fun dp(value: Int) = (density * value).roundToInt()
    private val root = FrameLayout(context)
    private val compact = LayoutInflater.from(context).inflate(R.layout.overlay_pill_compact, root, false)
    private val camera = LayoutInflater.from(context).inflate(R.layout.overlay_pill_camera, root, false)
    private val routeLabel = camera.findViewById<TextView>(R.id.islandRoute)
    private val arrivalLabel = camera.findViewById<TextView>(R.id.islandArrival)
    private val icon = requireNotNull(context.getDrawable(R.drawable.ic_bus_status)).mutate()
    private val gap = camera.findViewById<View>(R.id.cameraGap)
    private val islandBg = GradientDrawable().apply { setColor(Color.BLACK); cornerRadius = dp(100).toFloat() }
    private val expandedView = LayoutInflater.from(context).inflate(R.layout.overlay_pill_expanded, root, false)
    private val bg = GradientDrawable()
    private val detailBg = GradientDrawable().apply { setColor(0xFF111827.toInt()); cornerRadius = dp(21).toFloat() }
    private val dot = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val signal = compact.findViewById<View>(R.id.signal).also { it.background = dot }
    private val walker = compact.findViewById<View>(R.id.walker)
    private val label = compact.findViewById<TextView>(R.id.compactLabel)
    private val title = expandedView.findViewById<TextView>(R.id.expandedTitle)
    private val first = expandedView.findViewById<TextView>(R.id.firstBus)
    private val second = expandedView.findViewById<TextView>(R.id.nextBus)
    private val backupHint = expandedView.findViewById<TextView>(R.id.backupHint)
    private val leave = expandedView.findViewById<TextView>(R.id.leaveAdvice)
    private val dismiss = expandedView.findViewById<TextView>(R.id.dismissToday)
    private val updated = expandedView.findViewById<TextView>(R.id.lastUpdate)
    private val baseFlags = LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        LayoutParams.FLAG_NOT_TOUCH_MODAL
    private val params = LayoutParams(
        LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_APPLICATION_OVERLAY,
        baseFlags, PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "苏州盯车哨兵 · 实时胶囊"
        if (Build.VERSION.SDK_INT >= 30) {
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
    private var rule: SubscriptionEntity? = null
    private var state: RuntimeSnapshotEntity? = null
    private var backupSummary: String? = null
    // Service configuration may follow the focused rear activity. Always use display zero.
    private var attached = false
    private var expanded = false
    private var enabled = false
    private val insetToken = Any()
    private var islandEnabled = false
    private var placement = IslandPlacement()
    private var anchor: IslandFrame? = null
    private var useSystemIsland = false
    private var preview = false
    private var xRatio = .5f
    private var yDp = 0f
    private var hideUntil = 0L
    private var width = 0
    private var height = 0
    private var safeTop = 0
    private var collapseJob: Job? = null
    private var revealJob: Job? = null
    private var breathing: ValueAnimator? = null
    private var drag = false
    private var initialX = 0
    private var initialY = 0
    private var startX = 0f
    private var startY = 0f
    private var held = false
    private val longPress = Runnable {
        held = true
        root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    init {
        displays.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        if (Build.VERSION.SDK_INT < 30) {
            root.setOnApplyWindowInsetsListener { _, insets ->
                @Suppress("DEPRECATION")
                if (insets.stableInsetTop + dp(6) > safeTop) root.post { draw() }
                insets
            }
        }
        root.background = bg
        root.addView(compact)
        root.addView(camera)
        camera.background = islandBg
        root.addView(expandedView)
        compact.setOnClickListener { if (!preview) showExpanded(true) }
        camera.setOnClickListener { if (!preview) showExpanded(!expanded) }
        attachTouchHandlers()
        title.setOnClickListener { showExpanded(false) }
        expandedView.findViewById<ImageButton>(R.id.refresh).setOnClickListener {
            updated.text = "刷新中"
            onRefresh()
            armCollapse()
        }
        expandedView.findViewById<View>(R.id.openMap).setOnClickListener {
            if (!preview) {
                val id = rule?.id ?: return@setOnClickListener
                if (id > 0L) {
                    showExpanded(false)
                    runCatching {
                        context.startActivity(MainActivity.openMapIntent(context, id))
                    }
                }
            }
        }
        expandedView.findViewById<View>(R.id.hidePill).setOnClickListener { hideTenMinutes() }
        expandedView.findViewById<View>(R.id.disableIsland).setOnClickListener {
            if (!preview) {
                disableIsland()
                context.graph.scope.launch { store.setIslandEnabled(false) }
            }
        }
        dismiss.setOnClickListener { onDismiss() }
    }

    fun start(next: SubscriptionEntity) {
        collapseJob?.cancel()
        revealJob?.cancel()
        rule = next
        preview = false
        useSystemIsland = false
        enabled = next.enableFloatingPill
        islandEnabled = false
        hideUntil = 0
        expanded = false
        state = null
        detach()
    }

    private fun disableIsland() {
        islandEnabled = false
        enabled = rule?.enableFloatingPill == true
        expanded = false
        hideUntil = 0
        collapseJob?.cancel()
        revealJob?.cancel()
        detach()
    }

    fun update(row: RuntimeSnapshotEntity, prefs: UserPrefs, native: Boolean,
        currentRule: SubscriptionEntity? = null, backupLine: String? = null) {
        if (currentRule != null && currentRule.id == rule?.id) rule = currentRule
        state = row
        backupSummary = backupLine
        if (!prefs.islandEnabled) {
            if (islandEnabled || attached) disableIsland()
            return
        }
        islandEnabled = true
        if (!preview && hideUntil != prefs.hiddenUntil) {
            hideUntil = prefs.hiddenUntil
            scheduleReveal()
        }
        placement = prefs.island
        useSystemIsland = native
        if (!drag) {
            xRatio = prefs.xRatio
            yDp = prefs.yOffsetDp
        }
        draw()
    }

    /** Foreground settings preview, independent of monitoring, alerts and saved subscriptions. */
    fun preview(prefs: UserPrefs) {
        preview = true
        enabled = true
        rule = SubscriptionEntity(routeName = "814路", stationName = "示例车站")
        update(RuntimeSnapshotEntity(bus1Status = "APPROACHING", bus1Minutes = 8, bus1Stations = 4,
            lastSuccessEpochMs = System.currentTimeMillis()), prefs, native = false)
    }

    fun expand() {
        recall()
        if (attached && root.visibility == View.VISIBLE) showExpanded(true)
    }

    fun configurationChanged() = draw()

    fun recall() {
        if (!islandEnabled && state != null) return
        enabled = true
        if (hideUntil != 0L || state == null) {
            hideUntil = 0
            revealJob?.cancel()
            scope.launch { store.hideUntil(0) }
        }
        draw()
    }

    private fun hideTenMinutes() {
        val until = System.currentTimeMillis() + 10 * 60_000L
        hideUntil = until
        expanded = false
        collapseJob?.cancel()
        scope.launch { store.hideUntil(until) }
        scheduleReveal()
        draw()
    }

    private fun scheduleReveal() {
        revealJob?.cancel()
        val delayMs = hideUntil - System.currentTimeMillis()
        if (delayMs > 0L) revealJob = scope.launch {
            delay(delayMs)
            hideUntil = 0
            draw()
        }
    }

    private fun showExpanded(value: Boolean) {
        expanded = value
        armCollapse()
        draw()
        if (!attached) return
        // Leave the black cutout mask stationary while the detail panel opens.
        val target = if (value) expandedView else compact
        if (!target.isVisible) return
        target.animate().cancel()
        target.pivotX = params.width / 2f
        target.pivotY = 0f
        target.scaleX = if (value) .9f else .97f
        target.scaleY = if (value) .78f else .97f
        target.alpha = .7f
        target.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(if (value) 185L else 120L).start()
    }

    private fun armCollapse() {
        collapseJob?.cancel()
        if (expanded) collapseJob = scope.launch { delay(8_000L); showExpanded(false) }
    }

    private fun metrics() {
        val geometry = DisplayGeometry.read(manager, primary, density)
        width = geometry.width
        height = geometry.height
        @Suppress("DEPRECATION")
        val legacyStatus = if (Build.VERSION.SDK_INT < 30) root.rootWindowInsets?.stableInsetTop ?: 0 else 0
        safeTop = maxOf(geometry.status, legacyStatus) + dp(6)
        anchor = geometry.frame(placement)
    }

    private fun bindCamera(frame: IslandFrame, info: IslandContent) {
        routeLabel.text = info.route
        arrivalLabel.text = info.eta
        val accent = Color.parseColor(info.accent)
        icon.setTint(accent)
        arrivalLabel.setTextColor(accent)
        (camera.layoutParams as FrameLayout.LayoutParams).apply {
            width = frame.width
            height = frame.height
            leftMargin = 0
        }
        routeLabel.layoutParams.width = frame.wing
        arrivalLabel.layoutParams.width = frame.wing
        gap.layoutParams.width = frame.gap
        val showIcon = frame.wing >= dp(58) && info.route.length <= 5
        icon.setBounds(0, 0, dp(17), dp(17))
        routeLabel.setCompoundDrawablesRelative(icon.takeIf { showIcon }, null, null, null)
        // Physical space around the cutout remains fixed even with large accessibility fonts.
        // Keep a readable lower bound and let longer labels shrink only within their wing.
        fun fit(label: TextView, max: Int) {
            val minPx = dp(10).coerceAtLeast(1)
            val maxPx = dp(max).coerceAtLeast(minPx + 1)
            if (label.autoSizeMinTextSize != minPx || label.autoSizeMaxTextSize != maxPx)
                label.setAutoSizeTextTypeUniformWithConfiguration(minPx, maxPx, 1, TypedValue.COMPLEX_UNIT_PX)
        }
        fit(routeLabel, 14)
        fit(arrivalLabel, 15)
        camera.contentDescription = if (preview) "灵动岛位置预览" else
            "${info.route}，${info.eta}，点击" + if (expanded) "收起" else "展开"
        camera.requestLayout()
    }

    private fun draw() {
        val current = rule ?: return
        val row = state ?: return
        if (!islandEnabled || !enabled || useSystemIsland || !Settings.canDrawOverlays(context)) {
            detach()
            return
        }
        metrics()
        if (width > height || hideUntil > System.currentTimeMillis()) {
            expanded = false
            collapseJob?.cancel()
            releaseInset()
            root.visibility = View.GONE
            pulse(false)
            return
        }
        root.visibility = View.VISIBLE
        val model = BusStateEvaluator.restore(row, current.walkMinutes)
        val retry = row.consecutiveFailures > 0
        val loading = row.lastSuccessEpochMs == 0L
        val info = IslandContent.create(current, row, model)
        val urgent = info.urgent
        val live = info.live
        label.text = context.getString(R.string.pill_line, info.route, info.compact)
        label.setTextColor(if (urgent) 0xFFFFADAB.toInt() else Color.WHITE)
        compact.contentDescription = "${label.text}，点击展开，长按拖动，上滑暂隐"
        signal.isVisible = !urgent
        walker.isVisible = urgent
        dot.setColor(when {
            !live -> 0xFFABB8CA.toInt()
            model.first.status in setOf(AT_STATION, ARRIVING_SOON) -> 0xFF10B981.toInt()
            else -> 0xFF3B82F6.toInt()
        })
        bg.setColor(if (live) 0xEE111827.toInt() else 0xEE374151.toInt())
        bg.cornerRadius = dp(100).toFloat()
        title.text = context.getString(R.string.pill_title, current.shortRoute, current.stationName,
            if (current.endStation.isBlank()) "" else " (往${current.endStation})")
        title.contentDescription = "${title.text}，点击收起"
        dismiss.setText(if (row.isTemporaryMode) R.string.stop_temporary else R.string.stop_today)
        updated.text = if (retry) "重试中" else ageText(row.lastSuccessEpochMs, System.currentTimeMillis())
        first.text = context.getString(R.string.pill_first, model.first.full,
            if (model.firstMissed) "（可能赶不上）" else "")
        first.setTextColor(if (retry) 0xFFAAB7CA.toInt() else Color.WHITE)
        second.text = context.getString(R.string.pill_next, model.secondFull)
        second.setTextColor(0xFFDBE6F6.toInt())
        val backupText = backupSummary?.takeIf { it.isNotBlank() }
        backupHint.isVisible = backupText != null
        if (backupText != null) {
            backupHint.text = backupText
            backupHint.setTextColor(if (backupText.contains("更快")) 0xFF62EDBC.toInt() else 0xFFCBD5E1.toInt())
        }
        leave.isVisible = (model.advice.isNotEmpty() && model.pendingDeparture == null) || retry
        leave.text = when {
            retry -> if (loading) "连接失败，正在重试" else "显示上次数据 · ${ageText(row.lastSuccessEpochMs, System.currentTimeMillis())}"
            else -> "步行 ${current.walkMinutes} 分  →  " + (if (model.focusSecond) "下一班 · " else "") + model.advice
        }
        leave.setTextColor(if (urgent) 0xFFFF827F.toInt() else 0xFF9EC8FF.toInt())
        val frame = anchor
        expandedView.isVisible = expanded
        camera.isVisible = frame != null
        compact.isVisible = frame == null && !expanded
        if (frame != null) bindCamera(frame, info)
        // A Drawable has a single callback. Keep separate backgrounds when switching parents.
        root.background = if (frame == null && !expanded) bg else null
        expandedView.background = if (expanded) detailBg else null
        (expandedView.layoutParams as FrameLayout.LayoutParams).topMargin =
            if (frame == null) 0 else maxOf(frame.height + dp(6), safeTop - frame.top)
        params.flags = baseFlags or (if (expanded) LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH else 0) or
            (if (preview && frame == null) LayoutParams.FLAG_NOT_TOUCHABLE else 0)
        val max = (width - dp(16)).coerceAtLeast(1)
        val size = if (expanded) minOf(dp(376), max) else frame?.width ?: max
        val spec = if (expanded || frame != null) View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST
        if (frame != null && !drag) {
            params.x = (frame.centerX - size / 2).coerceIn(0, width - size)
            params.y = frame.top
            (camera.layoutParams as FrameLayout.LayoutParams).leftMargin = frame.left - params.x
        }
        root.measure(View.MeasureSpec.makeMeasureSpec(size, spec),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        params.width = root.measuredWidth.coerceAtMost(max)
        params.height = LayoutParams.WRAP_CONTENT
        if (frame == null && !drag) reposition()
        try {
            // A system cleanup can remove the window without destroying the service.
            if (attached && root.parent == null) attached = false
            if (attached) manager.updateViewLayout(root, params)
            else {
                manager.addView(root, params)
                attached = true
            }
            if (!expanded) {
                insetOwner = insetToken
                occupiedTopPx.value = if (frame != null) frame.bottom + dp(2)
                    else params.y + root.measuredHeight + dp(6)
            }
            pulse(urgent)
        } catch (_: RuntimeException) {
            detach()
        }
    }

    private val travel get() = (width - params.width).coerceAtLeast(0)
    private val bottom get() = maxOf(safeTop, height / 4 - (anchor?.height ?: compact.measuredHeight))
    private fun reposition() {
        params.x = (travel * xRatio).roundToInt().coerceIn(0, travel)
        params.y = (safeTop + yDp * density).roundToInt().coerceIn(safeTop, bottom)
    }

    private fun pulse(urgent: Boolean) {
        if (urgent && ValueAnimator.areAnimatorsEnabled()) {
            if (breathing == null) breathing = ValueAnimator.ofInt(90, 255).apply {
                duration = 850
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener {
                    val alert = Color.argb(it.animatedValue as Int, 239, 68, 68)
                    bg.setStroke(dp(2), alert)
                    detailBg.setStroke(dp(2), alert)
                    islandBg.setStroke(dp(1), alert)
                }
                start()
            }
        } else {
            breathing?.cancel()
            breathing = null
            islandBg.setStroke(if (urgent) dp(1) else 0, 0xFFEF4444.toInt())
            val border = if (urgent) 0xFFEF4444.toInt() else 0x33FFFFFF
            bg.setStroke(dp(if (urgent) 2 else 1), border)
            detailBg.setStroke(dp(if (urgent) 2 else 1), border)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTouchHandlers() {
        root.setOnTouchListener { _, event ->
            if (expanded && event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                showExpanded(false)
                true
            } else false
        }
        val gestures = View.OnTouchListener { view, event ->
            if (preview) return@OnTouchListener true
            val dx = event.rawX - startX
            val dy = event.rawY - startY
            val distance = maxOf(abs(dx), abs(dy))
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    initialX = params.x
                    initialY = params.y
                    drag = false
                    held = false
                    view.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    if (distance > dp(8)) {
                        view.removeCallbacks(longPress)
                        if (held) drag = true
                    }
                    if (drag) {
                        params.x = (initialX + dx).roundToInt().coerceIn(0, travel)
                        params.y = (initialY + dy).roundToInt().coerceIn(safeTop, bottom)
                        if (attached) runCatching { manager.updateViewLayout(root, params) }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.removeCallbacks(longPress)
                    val elapsed = event.eventTime - event.downTime
                    when {
                        drag && event.actionMasked == MotionEvent.ACTION_UP -> {
                            if (event.rawY < safeTop && abs(event.rawX - width / 2) < dp(58)) {
                                placement = IslandPlacement()
                                xRatio = .5f
                                yDp = 0f
                                context.graph.scope.launch { store.island(IslandPlacement()) }
                            } else {
                                placement = placement.copy(mode = IslandMode.FLOATING)
                                xRatio = if (travel == 0) .5f else params.x.toFloat() / travel
                                yDp = (params.y - safeTop) / density
                                val ratio = xRatio
                                val offset = yDp
                                context.graph.scope.launch { store.position(ratio, offset) }
                            }
                        }
                        event.actionMasked == MotionEvent.ACTION_CANCEL -> Unit
                        !held && dy < -dp(if (anchor != null) 11 else 22) && abs(dy) > abs(dx) && elapsed <= 450 -> hideTenMinutes()
                        !held && distance <= dp(8) -> view.performClick()
                    }
                    val wasDragging = drag
                    drag = false
                    held = false
                    if (wasDragging) draw()
                }
            }
            true
        }
        compact.setOnTouchListener(gestures)
        camera.setOnTouchListener(gestures)
    }

    private fun releaseInset() {
        if (insetOwner == insetToken) {
            insetOwner = null
            occupiedTopPx.value = 0
        }
    }

    private fun detach() {
        compact.removeCallbacks(longPress)
        camera.removeCallbacks(longPress)
        expandedView.animate().cancel()
        compact.animate().cancel()
        drag = false
        held = false
        releaseInset()
        pulse(false)
        if (attached || root.isAttachedToWindow) {
            try { manager.removeViewImmediate(root) } catch (_: Exception) { }
        }
        attached = false
    }

    fun destroy() {
        displays.unregisterDisplayListener(listener)
        collapseJob?.cancel()
        revealJob?.cancel()
        detach()
        rule = null
        state = null
    }

    companion object {
        // An inset for this app only. A collapsed or detached overlay never blocks a form field.
        private var insetOwner: Any? = null
        val occupiedTopPx = MutableStateFlow(0)
    }
}
