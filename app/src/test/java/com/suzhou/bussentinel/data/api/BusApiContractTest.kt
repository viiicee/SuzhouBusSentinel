package com.suzhou.bussentinel.data.api

import java.util.Base64
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class BusApiContractTest {
    @Test fun acceptsMixedTypesAndUnknownFields() {
        val station = BusJson.stations("""{"status":true,"items":[{"stationId":123,"stationName":"测试","latitude":"31.31500","longitude":120.2,"stationRoad":"","roadName":"南侧","direction":"向南","other":1}]}""").single()
        assertEquals(31.315, station.latitude!!, 0.000001)
        assertEquals("南侧 · 向南", station.hint)
        assertEquals("123", station.stationId)
        val route = BusJson.routes("""{"status":true,"items":[{"routeId":"000089","routeName":89,"nearbyForecastStation":2,"nearbyForecastDistance":"01240.1","predictArriveTime":6.9,"nearbyForecastStation2":"6","nearbyForecastDistance2":null,"predictArriveTime2":"N/A","busPredictList":[]}]}""").single()
        assertEquals("89路", route.label)
        assertEquals("000089", route.routeId)
        assertEquals(2, route.nearbyForecastStation)
        assertEquals(1240, route.nearbyForecastDistance)
        assertEquals(6, route.predictArriveTime)
        assertEquals(6, route.nearbyForecastStation2)
        assertNull(route.nearbyForecastDistance2)
        assertNull(route.predictArriveTime2)
    }

    @Test fun segmentBeatsRouteAndAmbiguousDirectionFailsClosed() {
        val a = RouteDto(routeId = "1", segmentId = "s")
        val b = a.copy(segmentId = "n")
        assertSame(b, BusJson.match(listOf(a, b), "n", "1"))
        assertNull(BusJson.match(listOf(a), "n", "1"))
        assertSame(a, BusJson.match(listOf(a), "", "1"))
        assertNull(BusJson.match(listOf(a, b), "", "1"))
        val blank = a.copy(segmentId = "")
        assertSame(blank, BusJson.match(listOf(blank), "s", "1"))
    }

    @Test fun serverFailureNotEmptySuccess() {
        assertThrows(BusResponseException::class.java) { BusJson.routes("""{"status":false,"msg":"忙"}""") }
        assertTrue(BusJson.routes("""{"status":true,"items":null}""").isEmpty())
    }

    private fun response(plain: String, encoding: String): MockResponse {
        val responseNonce = "sErVer12"
        val timestamp = "1234567890"
        val key = MessageDigest.getInstance("MD5").digest((responseNonce + "$" + timestamp).encodeToByteArray())
            .joinToString("") { "%02x".format(it) }.encodeToByteArray()
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        val iv = ByteArray(16) { it.toByte() }
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val body = Base64.getEncoder().encode(c.doFinal(plain.encodeToByteArray()))
        val out = ByteArrayOutputStream()
        (if (encoding == "gzip") GZIPOutputStream(out) else DeflaterOutputStream(out)).use { it.write(body) }
        return MockResponse().addHeader("content-encoding", encoding)
            .addHeader("X-ENCRYPTION-IV", Base64.getEncoder().encodeToString(iv))
            .addHeader("Nonce", responseNonce).addHeader("TimeStamp", timestamp)
            .setBody(Buffer().write(out.toByteArray()))
    }

    @Test fun realHttpHeadersCompressionQueriesAndResponseNonce() {
        MockWebServer().use { server ->
            val client = SuzhouBusApiClient(OkHttpClient(), server.url("/MiniApps/"))
            server.enqueue(response("""{"status":true,"items":[{"stationId":"01","stationName":"星海广场"}]}""", "gzip"))
            server.enqueue(response("""{"status":true,"items":[]}""", "deflate"))
            server.enqueue(response("""{"status":true,"items":[]}""", "gzip"))
            runBlocking {
                assertEquals("星海广场", client.search(" 星海广场 ").single().stationName)
                client.routes("01", 120.2, 31.31)
                client.routes("01", null, null, "dir-2")
            }
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/MiniApps/Query_ByStationName", request.requestUrl!!.encodedPath)
            assertEquals("星海广场", request.requestUrl!!.queryParameter("stationName"))
            assertTrue(request.getHeader("nonce")!!.matches(Regex("[a-zA-Z0-9]{8}")))
            assertTrue(request.getHeader("timestamp")!!.matches(Regex("[0-9]{10}")))
            assertEquals("application/json", request.getHeader("Content-Type"))
            assertEquals("gzip, deflate", request.getHeader("Accept-Encoding"))
            assertEquals("keep-alive", request.getHeader("Connection"))
            assertTrue(request.getHeader("User-Agent")!!.contains("MicroMessenger/8.0.75"))
            val preview = server.takeRequest().requestUrl!!
            assertEquals("/MiniApps/Query_ByStationID", preview.encodedPath)
            assertTrue(preview.queryParameter("requestId")!!.matches(Regex("[0-9]{19}")))
            assertEquals("120.2", preview.queryParameter("longitude"))
            assertEquals("31.31", preview.queryParameter("latitude"))
            assertNull(preview.queryParameter("segmentId"))
            val poll = server.takeRequest().requestUrl!!
            assertEquals("dir-2", poll.queryParameter("segmentId"))
            assertNull(poll.queryParameter("longitude"))
        }
    }
}
