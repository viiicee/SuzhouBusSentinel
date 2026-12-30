package com.suzhou.bussentinel.ui.map

import android.content.Context
import com.suzhou.bussentinel.domain.logic.CoordinateConverter
import java.io.File
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex

enum class MapBaseLayer(val label: String) {
    AMAP("高德标准路网"),
    OSM("OpenStreetMap");

    fun next(): MapBaseLayer = when (this) {
        AMAP -> OSM
        OSM -> AMAP
    }
}

object RouteMapTiles {
    @Volatile
    private var configured = false

    fun configureOsmdroid(context: Context) {
        if (configured) return
        synchronized(this) {
            if (configured) return
            val appContext = context.applicationContext
            val baseDir = File(appContext.cacheDir, "osmdroid").apply { mkdirs() }
            val tileCache = File(baseDir, "tiles").apply { mkdirs() }
            val config = Configuration.getInstance()
            config.userAgentValue = appContext.packageName
            config.osmdroidBasePath = baseDir
            config.osmdroidTileCache = tileCache
            configured = true
        }
    }

    val amapStandard: OnlineTileSourceBase = object : OnlineTileSourceBase(
        "AMapStandard",
        3,
        18,
        256,
        ".png",
        arrayOf(
            "https://webrd01.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8",
            "https://webrd02.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8",
            "https://webrd03.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8",
            "https://webrd04.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8",
        )
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            val x = MapTileIndex.getX(pMapTileIndex)
            val y = MapTileIndex.getY(pMapTileIndex)
            val z = MapTileIndex.getZoom(pMapTileIndex)
            return "${baseUrl}&x=$x&y=$y&z=$z"
        }
    }

    fun tileSourceFor(layer: MapBaseLayer): ITileSource = when (layer) {
        MapBaseLayer.AMAP -> amapStandard
        MapBaseLayer.OSM -> TileSourceFactory.MAPNIK
    }

    fun toMapPoint(latitude: Double, longitude: Double, layer: MapBaseLayer): GeoPoint = when (layer) {
        MapBaseLayer.AMAP -> GeoPoint(latitude, longitude)
        MapBaseLayer.OSM -> {
            val wgs = CoordinateConverter.gcj02ToWgs84(latitude, longitude)
            GeoPoint(wgs.latitude, wgs.longitude)
        }
    }
}
