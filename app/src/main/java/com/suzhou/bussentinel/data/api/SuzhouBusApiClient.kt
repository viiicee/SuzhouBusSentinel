package com.suzhou.bussentinel.data.api

import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl

interface BusApi {
    suspend fun search(name: String): List<StationDto>
    suspend fun routes(stationId: String, lng: Double?, lat: Double?, segmentId: String? = null): List<RouteDto>
    suspend fun allRoutes(): List<RouteSummaryDto> = emptyList()
    suspend fun routeStat(routeId: String): List<RouteStatDto> = emptyList()
    suspend fun busesBySegment(segmentId: String): List<RealtimeBusDto> = emptyList()
}

class SuzhouBusApiClient internal constructor(
    private val client: OkHttpClient = BusTransport.build(null),
    private val base: HttpUrl = BusTransport.BASE.toHttpUrl(),
) : BusApi {
    private val random = SecureRandom()
    private fun randomText(size: Int, alphabet: String) =
        buildString { repeat(size) { append(alphabet[random.nextInt(alphabet.length)]) } }

    override suspend fun search(name: String): List<StationDto> {
        val query = name.trim()
        require(query.isNotEmpty())
        return get("Query_ByStationName", mapOf("stationName" to query), BusJson::stations)
    }

    override suspend fun routes(stationId: String, lng: Double?, lat: Double?, segmentId: String?) =
        get("Query_ByStationID", mapOf(
            "stationId" to stationId,
            "requestId" to System.currentTimeMillis().toString() + randomText(6, "0123456789"),
            "longitude" to lng?.takeIf { it.isFinite() }?.toString(),
            "latitude" to lat?.takeIf { it.isFinite() }?.toString(),
            "segmentId" to segmentId?.takeIf { it.isNotBlank() }
        ), BusJson::routes)

    override suspend fun allRoutes(): List<RouteSummaryDto> =
        get("Require_AllRouteData", emptyMap(), BusJson::routeSummaries)

    override suspend fun routeStat(routeId: String): List<RouteStatDto> {
        val id = routeId.trim()
        require(id.isNotEmpty())
        return get("Require_RouteStatData", mapOf("routeId" to id), BusJson::routeStats)
    }

    override suspend fun busesBySegment(segmentId: String): List<RealtimeBusDto> {
        val id = segmentId.trim()
        require(id.isNotEmpty())
        return get("Query_BusBySegmentID", mapOf("segmentId" to id), BusJson::realtimeBuses)
    }

    private suspend fun <T> get(path: String, params: Map<String, String?>, parse: (String) -> T): T {
        val url = base.newBuilder().addPathSegment(path).apply {
            params.forEach { (key, value) -> if (value != null) addQueryParameter(key, value) }
        }.build()
        val request = Request.Builder().url(url)
            .header("Host", "${url.host}:${url.port}")
            .header("Connection", "keep-alive")
            .header("nonce", randomText(8, "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"))
            .header("timestamp", (System.currentTimeMillis() / 1000L).toString())
            .header("content-type", "application/json")
            .header("Accept-Encoding", "gzip, deflate")
            .header("User-Agent", "Mozilla/5.0 (iPhone; CPU OS 18_7 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 MicroMessenger/8.0.75(0x18004524) NetType/5G Language/zh_CN")
            .build()
        return suspendCancellableCoroutine { result ->
            val call = client.newCall(request)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = result.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    val parsed = try {
                        response.use {
                            if (!it.isSuccessful) throw IOException("公交服务错误 ${it.code}")
                            val stream = it.body?.byteStream() ?: throw IOException("公交响应为空")
                            val body = readBody(stream, it.header("Content-Encoding"))
                            parse(SuzhouBusDecryptor.decrypt(body, it.header("x-encryption-iv"),
                                it.header("nonce"), it.header("timestamp")))
                        }
                    } catch (e: Exception) {
                        result.resumeWithException(e)
                        return
                    }
                    result.resume(parsed)
                }
            })
        }
    }

    private fun readBody(stream: InputStream, encoding: String?): String {
        var inflater: Inflater? = null
        val decoded = when (encoding?.lowercase()) {
            "gzip" -> GZIPInputStream(stream)
            "deflate" -> {
                val bytes = PushbackInputStream(stream)
                val first = bytes.read()
                if (first != -1) bytes.unread(first)
                inflater = Inflater((first and 0x0f) != 8)
                InflaterInputStream(bytes, inflater)
            }
            else -> stream
        }
        try {
            return decoded.bufferedReader(Charsets.US_ASCII).use { reader ->
                val result = StringBuilder()
                val buffer = CharArray(8192)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    if (result.length + count > 4 * 1024 * 1024) throw IOException("响应过大")
                    result.append(buffer, 0, count)
                }
                result.toString()
            }
        } finally {
            inflater?.end()
        }
    }
}
