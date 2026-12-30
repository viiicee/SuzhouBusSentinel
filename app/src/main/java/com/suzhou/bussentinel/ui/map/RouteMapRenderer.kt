package com.suzhou.bussentinel.ui.map

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import com.suzhou.bussentinel.data.api.RealtimeBusDto
import com.suzhou.bussentinel.data.api.RouteStatDto
import com.suzhou.bussentinel.data.api.RouteStatStationDto
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import kotlin.math.abs
import kotlin.math.hypot
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline

/**
 * Owns all osmdroid overlays (route polyline, station markers, boarding stop badge,
 * animated real-time bus markers) and camera helpers for a single [MapView].
 */
internal class RouteMapRenderer(
    private val context: Context,
    private val mapView: MapView,
    private val onStationSelected: (RouteStatStationDto) -> Unit = {},
    private val onFollowChanged: (String?) -> Unit = {},
) {
    private val density = context.resources.displayMetrics.density
    private var currentLayer: MapBaseLayer? = null
    private var renderedRouteKey: String? = null
    private var hasInitialCentered = false
    private var followedBusKey: String? = null
    private var downX = 0f
    private var downY = 0f

    init {
        attachDragCancelListener()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragCancelListener() {
        val slop = 16f * density
        mapView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                }
                MotionEvent.ACTION_MOVE -> {
                    if (followedBusKey != null && hypot(event.x - downX, event.y - downY) > slop) {
                        stopFollowing()
                    }
                }
            }
            false
        }
    }

    fun stopFollowing() {
        if (followedBusKey != null) {
            followedBusKey = null
            onFollowChanged(null)
        }
    }

    private var routePolyline: Polyline? = null
    private val stationMarkers = mutableListOf<Marker>()
    private val busMarkers = mutableMapOf<String, Marker>()
    private val busAnimators = mutableMapOf<String, ValueAnimator>()

    private val normalStopIcon: Drawable by lazy { createNormalStationDrawable() }
    private val cancelledStopIcon: Drawable by lazy { createNormalStationDrawable(cancelled = true) }
    private val busIcon: Drawable by lazy { createBusArrowDrawable() }

    private var lastStat: RouteStatDto? = null
    private var lastRule: SubscriptionEntity? = null
    private var lastBuses: List<RealtimeBusDto> = emptyList()

    fun render(state: RouteMapState) {
        val layerChanged = currentLayer != state.baseLayer
        if (layerChanged) {
            currentLayer = state.baseLayer
            mapView.setTileSource(RouteMapTiles.tileSourceFor(state.baseLayer))
            // Force full redraw of route & buses in the new coordinate system.
            renderedRouteKey = null
        }

        val rule = state.rule
        val stat = state.routeStat
        lastRule = rule
        lastStat = stat
        lastBuses = state.buses

        val activeStationId = state.activeStationId
        val activeStationName = state.activeStationName
        val routeKey = if (stat != null) {
            "${state.baseLayer.name}|${stat.routeId}|${stat.segmentId}|$activeStationId|$activeStationName|${stat.stations.size}|${stat.linepath.size}"
        } else null

        if (routeKey != null && routeKey != renderedRouteKey) {
            rebuildStaticLayers(stat!!, activeStationId, activeStationName, state.previewStation != null, state.baseLayer)
            renderedRouteKey = routeKey
        }

        updateBusMarkers(state.buses, state.baseLayer, animate = !layerChanged)

        if (!hasInitialCentered && (stat != null || state.buses.isNotEmpty() || (rule?.stationLat != null && rule.stationLng != null))) {
            hasInitialCentered = true
            focusBoardingAndNearestBus(animate = false)
        }

        mapView.invalidate()
    }

    fun focusBoardingAndNearestBus(animate: Boolean = true) {
        val layer = currentLayer ?: MapBaseLayer.AMAP
        val targetGeo = resolveTargetStationGeo(layer)
        val nearestBusGeo = resolveNearestApproachingBusGeo(layer, targetGeo)

        when {
            targetGeo != null && nearestBusGeo != null -> {
                val points = listOf(targetGeo, nearestBusGeo)
                val distDeg = hypot(
                    targetGeo.latitude - nearestBusGeo.latitude,
                    targetGeo.longitude - nearestBusGeo.longitude
                )
                if (distDeg < 0.0008) {
                    moveToPoint(targetGeo, 16.0, animate)
                } else {
                    zoomToPoints(points, paddingDp = 88, maxZoom = 16.5, animate = animate)
                }
            }
            targetGeo != null -> moveToPoint(targetGeo, 15.5, animate)
            else -> focusFullRoute(animate)
        }
    }

    fun focusFullRoute(animate: Boolean = true) {
        val layer = currentLayer ?: MapBaseLayer.AMAP
        val points = mutableListOf<GeoPoint>()
        lastStat?.linepath?.filter { it.isValid }?.forEach {
            points += RouteMapTiles.toMapPoint(it.latitude!!, it.longitude!!, layer)
        }
        if (points.isEmpty()) {
            lastStat?.stations?.filter { it.hasValidLocation }?.forEach {
                points += RouteMapTiles.toMapPoint(it.latitude!!, it.longitude!!, layer)
            }
        }
        lastBuses.filter { it.hasValidLocation }.forEach {
            points += RouteMapTiles.toMapPoint(it.latitude!!, it.longitude!!, layer)
        }
        resolveTargetStationGeo(layer)?.let { points += it }
        if (points.isEmpty()) {
            // Default to Suzhou city center if nothing is loaded yet.
            moveToPoint(RouteMapTiles.toMapPoint(31.3017, 120.6196, layer), 12.5, animate)
        } else if (points.size == 1) {
            moveToPoint(points.first(), 15.5, animate)
        } else {
            zoomToPoints(points, paddingDp = 64, maxZoom = 16.0, animate = animate)
        }
    }

    fun focusStation(station: RouteStatStationDto, animate: Boolean = true) {
        if (!station.hasValidLocation) return
        val layer = currentLayer ?: MapBaseLayer.AMAP
        val point = RouteMapTiles.toMapPoint(station.latitude!!, station.longitude!!, layer)
        moveToPoint(point, 16.0, animate)
    }

    fun setDarkTiles(enabled: Boolean) {
        val tiles = mapView.overlayManager.tilesOverlay
        tiles.setColorFilter(if (enabled) DARK_TILE_FILTER else null)
        mapView.invalidate()
    }

    fun detach() {
        busAnimators.values.forEach { it.cancel() }
        busAnimators.clear()
        busMarkers.clear()
        stationMarkers.clear()
        routePolyline = null
        mapView.overlays.clear()
        mapView.onDetach()
    }

    private fun rebuildStaticLayers(
        stat: RouteStatDto,
        targetId: String,
        targetName: String,
        isPreviewStop: Boolean,
        layer: MapBaseLayer,
    ) {
        // Remove old static overlays while keeping bus markers on top.
        routePolyline?.let { mapView.overlays.remove(it) }
        stationMarkers.forEach { mapView.overlays.remove(it) }
        stationMarkers.clear()

        val sortedStations = stat.stations.sortedBy { it.stationSort ?: Int.MAX_VALUE }
        val polylinePoints = stat.linepath
            .filter { it.isValid }
            .map { RouteMapTiles.toMapPoint(it.latitude!!, it.longitude!!, layer) }
            .ifEmpty {
                sortedStations
                    .filter { it.hasValidLocation }
                    .map { RouteMapTiles.toMapPoint(it.latitude!!, it.longitude!!, layer) }
            }

        if (polylinePoints.size >= 2) {
            val line = Polyline(mapView).apply {
                setPoints(polylinePoints)
                outlinePaint.color = ROUTE_LINE_COLOR
                outlinePaint.strokeWidth = 12f
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
                outlinePaint.isAntiAlias = true
            }
            routePolyline = line
            mapView.overlays.add(0, line)
        }

        var targetStationMarker: Marker? = null

        sortedStations.forEach { station ->
            if (!station.hasValidLocation) return@forEach
            val isTarget = (targetId.isNotBlank() && station.stationId.equals(targetId, ignoreCase = true)) ||
                (targetId.isBlank() && targetName.isNotBlank() && station.stationName == targetName)

            val marker = Marker(mapView).apply {
                position = RouteMapTiles.toMapPoint(station.latitude!!, station.longitude!!, layer)
                title = buildStationTitle(station, isTarget, isPreviewStop)
                snippet = buildStationSnippet(station)
                if (isTarget) {
                    icon = createTargetStationDrawable(station.stationName, isPreviewStop)
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                } else {
                    icon = if (station.tempCancelStop == 1) cancelledStopIcon else normalStopIcon
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                }
                setOnMarkerClickListener { clicked, _ ->
                    clicked.showInfoWindow()
                    onStationSelected(station)
                    true
                }
            }
            if (isTarget) {
                targetStationMarker = marker
            } else {
                stationMarkers += marker
            }
        }

        // Insert normal stations above the polyline, then target station above normal stations,
        // keeping all bus markers at the very top of the overlay stack.
        val insertBase = if (routePolyline != null) 1 else 0
        stationMarkers.forEachIndexed { idx, marker ->
            mapView.overlays.add(insertBase + idx, marker)
        }
        targetStationMarker?.let { marker ->
            stationMarkers += marker
            mapView.overlays.add(insertBase + stationMarkers.size - 1, marker)
        }
    }

    private fun updateBusMarkers(buses: List<RealtimeBusDto>, layer: MapBaseLayer, animate: Boolean) {
        val activeKeys = mutableSetOf<String>()
        buses.forEach { bus ->
            if (!bus.hasValidLocation) return@forEach
            val key = bus.stableKey
            if (key.isBlank()) return@forEach
            activeKeys += key

            val targetPos = RouteMapTiles.toMapPoint(bus.latitude!!, bus.longitude!!, layer)
            val targetRot = normalizeBearing(bus.rotation)

            val existing = busMarkers[key]
            if (existing == null) {
                val marker = Marker(mapView).apply {
                    position = targetPos
                    icon = busIcon
                    isFlat = true
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    rotation = toOsmdroidRotation(targetRot)
                    title = bus.displayName
                    snippet = buildBusSnippet(bus)
                    setOnMarkerClickListener { clicked, _ ->
                        clicked.showInfoWindow()
                        followedBusKey = key
                        onFollowChanged(bus.displayName)
                        moveToPoint(clicked.position, maxOf(mapView.zoomLevelDouble, 15.8), animate = true)
                        true
                    }
                }
                busMarkers[key] = marker
                mapView.overlays.add(marker)
            } else {
                existing.title = bus.displayName
                existing.snippet = buildBusSnippet(bus)
                existing.setOnMarkerClickListener { clicked, _ ->
                    clicked.showInfoWindow()
                    followedBusKey = key
                    onFollowChanged(bus.displayName)
                    moveToPoint(clicked.position, maxOf(mapView.zoomLevelDouble, 15.8), animate = true)
                    true
                }
                if (animate) {
                    animateBusMarker(key, existing, targetPos, toOsmdroidRotation(targetRot))
                } else {
                    busAnimators.remove(key)?.cancel()
                    existing.position = targetPos
                    existing.rotation = toOsmdroidRotation(targetRot)
                }
            }
            if (followedBusKey == key) {
                mapView.post { mapView.controller.animateTo(targetPos) }
            }
        }

        // Remove buses that are no longer online.
        val staleKeys = busMarkers.keys.filter { it !in activeKeys }
        staleKeys.forEach { key ->
            if (followedBusKey == key) stopFollowing()
            busAnimators.remove(key)?.cancel()
            busMarkers.remove(key)?.let { marker ->
                marker.closeInfoWindow()
                mapView.overlays.remove(marker)
            }
        }
    }

    private fun animateBusMarker(key: String, marker: Marker, toPos: GeoPoint, toRot: Float) {
        busAnimators.remove(key)?.cancel()
        val fromPos = marker.position
        val fromRot = marker.rotation
        val deltaRot = shortestAngleDelta(fromRot, toRot)

        val samePosition = abs(fromPos.latitude - toPos.latitude) < 1e-7 &&
            abs(fromPos.longitude - toPos.longitude) < 1e-7
        if (samePosition && abs(deltaRot) < 0.5f) {
            marker.position = toPos
            marker.rotation = toRot
            return
        }

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = BUS_ANIMATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                val lat = fromPos.latitude + (toPos.latitude - fromPos.latitude) * t
                val lng = fromPos.longitude + (toPos.longitude - fromPos.longitude) * t
                marker.position = GeoPoint(lat, lng)
                marker.rotation = fromRot + deltaRot * t
                mapView.invalidate()
            }
        }
        busAnimators[key] = animator
        animator.start()
    }

    private fun resolveTargetStationGeo(layer: MapBaseLayer): GeoPoint? {
        val rule = lastRule
        val stations = lastStat?.stations.orEmpty()
        val matched = stations.firstOrNull {
            !rule?.stationId.isNullOrBlank() && it.stationId.equals(rule?.stationId, ignoreCase = true)
        } ?: stations.firstOrNull {
            !rule?.stationName.isNullOrBlank() && it.stationName == rule?.stationName
        }
        if (matched != null && matched.hasValidLocation) {
            return RouteMapTiles.toMapPoint(matched.latitude!!, matched.longitude!!, layer)
        }
        val lat = rule?.stationLat
        val lng = rule?.stationLng
        if (lat != null && lng != null && lat.isFinite() && lng.isFinite() && !(lat == 0.0 && lng == 0.0)) {
            return RouteMapTiles.toMapPoint(lat, lng, layer)
        }
        return null
    }

    private fun resolveNearestApproachingBusGeo(layer: MapBaseLayer, targetGeo: GeoPoint?): GeoPoint? {
        val validBuses = lastBuses.filter { it.hasValidLocation }
        if (validBuses.isEmpty()) return null

        val rule = lastRule
        val targetSort = lastStat?.stations?.firstOrNull {
            !rule?.stationId.isNullOrBlank() && it.stationId.equals(rule?.stationId, ignoreCase = true)
        }?.stationSort

        // Prefer the closest bus heading toward the target boarding stop (arriveStationNo <= targetSort).
        if (targetSort != null) {
            val approaching = validBuses
                .filter { it.arriveStationNo != null && it.arriveStationNo <= targetSort }
                .minByOrNull { targetSort - (it.arriveStationNo ?: 0) }
            if (approaching != null) {
                return RouteMapTiles.toMapPoint(approaching.latitude!!, approaching.longitude!!, layer)
            }
        }

        if (targetGeo != null) {
            val nearest = validBuses.minByOrNull { bus ->
                val p = RouteMapTiles.toMapPoint(bus.latitude!!, bus.longitude!!, layer)
                hypot(p.latitude - targetGeo.latitude, p.longitude - targetGeo.longitude)
            }
            if (nearest != null) {
                return RouteMapTiles.toMapPoint(nearest.latitude!!, nearest.longitude!!, layer)
            }
        }

        return validBuses.firstOrNull()?.let {
            RouteMapTiles.toMapPoint(it.latitude!!, it.longitude!!, layer)
        }
    }

    private fun moveToPoint(point: GeoPoint, zoom: Double, animate: Boolean) {
        mapView.post {
            if (animate) {
                mapView.controller.animateTo(point, zoom, 450L)
            } else {
                mapView.controller.setZoom(zoom)
                mapView.controller.setCenter(point)
            }
        }
    }

    private fun zoomToPoints(points: List<GeoPoint>, paddingDp: Int, maxZoom: Double, animate: Boolean) {
        val box = BoundingBox.fromGeoPointsSafe(points)
        val paddingPx = (paddingDp * density).toInt()
        mapView.post {
            if (mapView.width > 0 && mapView.height > 0) {
                mapView.zoomToBoundingBox(box, animate, paddingPx, maxZoom, 450L)
            } else {
                mapView.controller.setZoom(minOf(15.0, maxZoom))
                mapView.controller.setCenter(box.centerWithDateLine)
            }
        }
    }

    private fun buildStationTitle(station: RouteStatStationDto, isTarget: Boolean, isPreview: Boolean): String =
        when {
            isTarget && isPreview -> "预览站点 · ${station.stationName}"
            isTarget -> "上车站 · ${station.stationName}"
            else -> station.stationName
        }

    private fun buildStationSnippet(station: RouteStatStationDto): String {
        val parts = mutableListOf<String>()
        station.stationSort?.let { parts += "第 $it 站" }
        if (station.roadHint.isNotEmpty()) parts += station.roadHint
        if (station.tempCancelStop == 1) parts += "⚠ 临时取消停靠"
        return parts.joinToString("\n")
    }

    private fun buildBusSnippet(bus: RealtimeBusDto): String {
        val lines = mutableListOf<String>()
        val station = bus.arriveStationName?.takeIf { it.isNotBlank() } ?: "行驶中"
        val status = when (bus.inoutType) {
            1 -> "进站"
            2 -> "离站"
            else -> ""
        }
        lines += if (status.isNotEmpty()) "最近站点：$station（$status）" else "最近站点：$station"
        bus.gpsTime?.takeIf { it.isNotBlank() }?.let { lines += "GPS 更新：$it" }
        lines += "车厢拥挤度：${crowdLabel(bus.crowdInCar)}"
        return lines.joinToString("\n")
    }

    private fun crowdLabel(crowd: Int?): String = when (crowd) {
        0 -> "舒适"
        1 -> "较舒适"
        2 -> "适中"
        3 -> "较拥挤"
        4 -> "拥挤"
        else -> "暂无"
    }

    private fun createNormalStationDrawable(cancelled: Boolean = false): Drawable {
        val size = (14 * density).toInt().coerceAtLeast(12)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val center = size / 2f
        val radius = size * 0.36f
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (cancelled) Color.parseColor("#FEE2E2") else Color.WHITE
            style = Paint.Style.FILL
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (cancelled) Color.parseColor("#EF4444") else ROUTE_LINE_COLOR
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * density
        }
        canvas.drawCircle(center, center, radius, fill)
        canvas.drawCircle(center, center, radius, stroke)
        return BitmapDrawable(context.resources, bitmap)
    }

    private fun createTargetStationDrawable(stationName: String, isPreview: Boolean = false): Drawable {
        val prefix = if (isPreview) "预览 · " else "上车站 · "
        val label = "$prefix${stationName.take(10)}"
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 12f * density
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val textWidth = textPaint.measureText(label)
        val padH = 10f * density
        val pillH = 26f * density
        val pinH = 12f * density
        val dotR = 6f * density
        val width = (textWidth + padH * 2).toInt().coerceAtLeast((56 * density).toInt())
        val height = (pillH + pinH + dotR * 2 + 4 * density).toInt()

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(65, 15, 23, 42)
            style = Paint.Style.FILL
        }
        val pillRect = RectF(1f * density, 1f * density, width - 1f * density, pillH)
        canvas.drawRoundRect(
            RectF(pillRect.left, pillRect.top + 1.5f * density, pillRect.right, pillRect.bottom + 1.5f * density),
            pillH / 2f, pillH / 2f, shadowPaint
        )

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TARGET_EMERALD_COLOR
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * density
        }
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, bgPaint)
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, borderPaint)

        // Draw small pointer triangle.
        val cx = width / 2f
        val tri = Path().apply {
            moveTo(cx - 5f * density, pillH - 1f * density)
            lineTo(cx + 5f * density, pillH - 1f * density)
            lineTo(cx, pillH + 7f * density)
            close()
        }
        canvas.drawPath(tri, bgPaint)

        // Draw label text centered in pill.
        val fm = textPaint.fontMetrics
        val textY = pillRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, (width - textWidth) / 2f, textY, textPaint)

        // Draw bottom emerald dot on the exact stop location.
        val dotCy = height - dotR - 2f * density
        canvas.drawCircle(cx, dotCy, dotR, bgPaint)
        canvas.drawCircle(cx, dotCy, dotR, borderPaint)

        return BitmapDrawable(context.resources, bitmap)
    }

    private fun createBusArrowDrawable(): Drawable {
        val w = (42 * density).toInt().coerceAtLeast(42)
        val h = (48 * density).toInt().coerceAtLeast(48)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = w / 2f

        val bodyW = 20f * density
        val bodyH = 33f * density
        val bodyLeft = cx - bodyW / 2f
        val bodyRight = cx + bodyW / 2f
        val bodyTop = 10.5f * density
        val bodyBottom = bodyTop + bodyH
        val cornerR = 5.5f * density
        val bodyRect = RectF(bodyLeft, bodyTop, bodyRight, bodyBottom)

        // 1. Soft layered drop shadow underneath the bus for 2.5D elevation over the route line.
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        for (i in 3 downTo 1) {
            shadowPaint.color = Color.argb(18 * (4 - i), 15, 23, 42)
            val spread = i * 1.3f * density
            val shadowRect = RectF(
                bodyLeft - spread,
                bodyTop - spread * 0.4f + 1.8f * density,
                bodyRight + spread,
                bodyBottom + spread + 1.8f * density
            )
            canvas.drawRoundRect(shadowRect, cornerR + spread * 0.6f, cornerR + spread * 0.6f, shadowPaint)
        }

        // 2. Sleek AMap-style directional nose chevron pointing North (0°).
        val chevron = Path().apply {
            moveTo(cx, 1.5f * density)
            lineTo(cx + 5.2f * density, 7.2f * density)
            lineTo(cx, 5.4f * density)
            lineTo(cx - 5.2f * density, 7.2f * density)
            close()
        }
        val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
            strokeJoin = Paint.Join.ROUND
        }
        val chevronFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BUS_ARROW_COLOR
            style = Paint.Style.FILL
        }
        canvas.drawPath(chevron, whiteStroke)
        canvas.drawPath(chevron, chevronFill)

        // 3. Subtle side mirrors near the front windshield.
        val mirrorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1D4ED8")
            style = Paint.Style.FILL
        }
        val mirrorTop = bodyTop + 5.8f * density
        val mirrorBottom = mirrorTop + 3.2f * density
        val leftMirror = RectF(bodyLeft - 2.3f * density, mirrorTop, bodyLeft + 0.6f * density, mirrorBottom)
        val rightMirror = RectF(bodyRight - 0.6f * density, mirrorTop, bodyRight + 2.3f * density, mirrorBottom)
        canvas.drawRoundRect(leftMirror, 1.2f * density, 1.2f * density, whiteStroke)
        canvas.drawRoundRect(rightMirror, 1.2f * density, 1.2f * density, whiteStroke)
        canvas.drawRoundRect(leftMirror, 1.2f * density, 1.2f * density, mirrorPaint)
        canvas.drawRoundRect(rightMirror, 1.2f * density, 1.2f * density, mirrorPaint)

        // 4. Crisp white outer halo + vibrant transit-blue bus chassis.
        val chassisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                bodyLeft, bodyTop, bodyRight, bodyBottom,
                Color.parseColor("#3B82F6"), Color.parseColor("#1D4ED8"),
                Shader.TileMode.CLAMP
            )
        }
        val outerHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
        }
        canvas.drawRoundRect(bodyRect, cornerR, cornerR, chassisPaint)
        canvas.drawRoundRect(bodyRect, cornerR, cornerR, outerHalo)

        // 5. Curved dark panoramic front windshield with glass specular highlight.
        val wsRect = RectF(
            bodyLeft + 2.2f * density,
            bodyTop + 2.8f * density,
            bodyRight - 2.2f * density,
            bodyTop + 8.8f * density
        )
        val windshieldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                wsRect.left, wsRect.top, wsRect.right, wsRect.bottom,
                Color.parseColor("#0F172A"), Color.parseColor("#1E3A8A"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(wsRect, 3.0f * density, 3.0f * density, windshieldPaint)

        val glarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(95, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(
            wsRect.left + 2.4f * density, wsRect.top + 1.8f * density,
            wsRect.left + 7.2f * density, wsRect.top + 1.8f * density,
            glarePaint
        )

        // 6. Clean pearl-white roof deck with subtle AC unit vents (classic AMap top-down bus detail).
        val roofRect = RectF(
            bodyLeft + 2.3f * density,
            bodyTop + 10.2f * density,
            bodyRight - 2.3f * density,
            bodyBottom - 6.2f * density
        )
        val roofPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                roofRect.left, roofRect.top, roofRect.left, roofRect.bottom,
                Color.WHITE, Color.parseColor("#E8F0FE"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(roofRect, 2.8f * density, 2.8f * density, roofPaint)

        val acPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CBD5E1")
            style = Paint.Style.FILL
        }
        val ac1 = RectF(
            roofRect.left + 2.6f * density,
            roofRect.top + 2.6f * density,
            roofRect.right - 2.6f * density,
            roofRect.top + 6.4f * density
        )
        val ac2 = RectF(
            roofRect.left + 3.2f * density,
            roofRect.bottom - 5.8f * density,
            roofRect.right - 3.2f * density,
            roofRect.bottom - 2.6f * density
        )
        canvas.drawRoundRect(ac1, 1.4f * density, 1.4f * density, acPaint)
        canvas.drawRoundRect(ac2, 1.2f * density, 1.2f * density, acPaint)

        // 7. Slim dark rear window.
        val rearWsRect = RectF(
            bodyLeft + 3.0f * density,
            bodyBottom - 4.8f * density,
            bodyRight - 3.0f * density,
            bodyBottom - 2.1f * density
        )
        val rearWsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E293B")
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(rearWsRect, 1.4f * density, 1.4f * density, rearWsPaint)

        // 8. Front headlights (warm amber) & rear tail lights (subtle red).
        val headlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FDE047")
            style = Paint.Style.FILL
        }
        val tailLightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F87171")
            style = Paint.Style.FILL
        }
        val lightR = 1.35f * density
        canvas.drawCircle(bodyLeft + 3.6f * density, bodyTop + 1.6f * density, lightR, headlightPaint)
        canvas.drawCircle(bodyRight - 3.6f * density, bodyTop + 1.6f * density, lightR, headlightPaint)
        canvas.drawCircle(bodyLeft + 3.6f * density, bodyBottom - 1.3f * density, 1.1f * density, tailLightPaint)
        canvas.drawCircle(bodyRight - 3.6f * density, bodyBottom - 1.3f * density, 1.1f * density, tailLightPaint)

        return BitmapDrawable(context.resources, bitmap)
    }

    companion object {
        private const val ROUTE_LINE_COLOR = 0xFF2563EB.toInt()
        private const val TARGET_EMERALD_COLOR = 0xFF10B981.toInt()
        private const val BUS_ARROW_COLOR = 0xFFF97316.toInt()
        private const val BUS_ANIMATION_MS = 800L

        // Soft dark-mode map tile filter (inverts bright white roads into calm slate-navy while keeping labels readable).
        private val DARK_TILE_FILTER = ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    -0.82f, 0f, 0f, 0f, 228f,
                    0f, -0.82f, 0f, 0f, 232f,
                    0f, 0f, -0.76f, 0f, 240f,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
        )

        internal fun normalizeBearing(rotation: Double?): Float {
            if (rotation == null || !rotation.isFinite()) return 0f
            val mod = (rotation % 360.0 + 360.0) % 360.0
            return mod.toFloat()
        }

        // osmdroid Marker.setRotation() rotates counter-clockwise when drawing with canvas.rotate(-mBearing).
        // Negating clockwise compass bearing (0=North, 90=East, 180=South) aligns the arrow with travel direction.
        internal fun toOsmdroidRotation(compassDegrees: Float): Float = -compassDegrees

        internal fun shortestAngleDelta(from: Float, to: Float): Float {
            var diff = (to - from) % 360f
            if (diff > 180f) diff -= 360f
            if (diff < -180f) diff += 360f
            return diff
        }
    }
}
