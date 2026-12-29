package com.suzhou.bussentinel.data.api

import java.io.IOException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.*

private fun Decoder.number() = ((this as JsonDecoder).decodeJsonElement() as? JsonPrimitive)
    ?.contentOrNull?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }

object FlexibleInt : KSerializer<Int?> {
    override val descriptor = Int.serializer().nullable.descriptor
    override fun deserialize(decoder: Decoder): Int? =
        decoder.number()?.takeIf { it in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble() }?.toInt()
    override fun serialize(encoder: Encoder, value: Int?) =
        encoder.encodeSerializableValue(Int.serializer().nullable, value)
}

object FlexibleDouble : KSerializer<Double?> {
    override val descriptor = Double.serializer().nullable.descriptor
    override fun deserialize(decoder: Decoder) = decoder.number()
    override fun serialize(encoder: Encoder, value: Double?) =
        encoder.encodeSerializableValue(Double.serializer().nullable, value)
}

@Serializable
data class StationDto(
    val stationId: String = "",
    val stationName: String = "",
    @Serializable(with = FlexibleDouble::class) val latitude: Double? = null,
    @Serializable(with = FlexibleDouble::class) val longitude: Double? = null,
    val stationRoad: String? = null,
    val stationDirect: String? = null,
    val roadName: String? = null,
    val direction: String? = null,
    val stationNum: String? = null,
) {
    val hint: String get() = listOfNotNull(
        stationRoad?.takeUnless(String::isBlank) ?: roadName,
        stationDirect?.takeUnless(String::isBlank) ?: direction
    ).map(String::trim).filter(String::isNotEmpty).distinct().joinToString(" · ")
}

@Serializable
data class RouteDto(
    val routeId: String = "",
    val routeName: String = "",
    val segmentId: String = "",
    val startStation: String = "",
    val endStation: String = "",
    val startTime: String? = null,
    val endTime: String? = null,
    val leaveTime: String? = null,
    @Serializable(with = FlexibleInt::class) val nearbyForecastStation: Int? = null,
    @Serializable(with = FlexibleInt::class) val nearbyForecastDistance: Int? = null,
    @Serializable(with = FlexibleInt::class) val predictArriveTime: Int? = null,
    @Serializable(with = FlexibleInt::class) val nearbyForecastStation2: Int? = null,
    @Serializable(with = FlexibleInt::class) val nearbyForecastDistance2: Int? = null,
    @Serializable(with = FlexibleInt::class) val predictArriveTime2: Int? = null,
) {
    val label get() = routeName.trim().let { if (it.isNotEmpty() && it.all(Char::isDigit)) it + "路" else it }
}

class BusResponseException(message: String) : IOException(message)

object BusJson {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val numberOrText = setOf("routeId", "routeName", "segmentId", "stationId", "stationNum", "direction")

    private inline fun <reified T> items(text: String): List<T> {
        val root = json.parseToJsonElement(text).jsonObject
        if (root["status"]?.jsonPrimitive?.booleanOrNull != true) {
            throw BusResponseException(root["msg"]?.jsonPrimitive?.contentOrNull ?: "公交服务暂不可用")
        }
        val items = when (val raw = root["items"]) {
            null, JsonNull -> return emptyList()
            is JsonArray -> raw
            else -> throw BusResponseException("公交数据格式有变")
        }
        val valid = items.mapNotNull { element ->
            if (element !is JsonObject) return@mapNotNull null
            val normalized = JsonObject(element.mapValues { (key, value) ->
                if (key in numberOrText && value is JsonPrimitive && value !is JsonNull) {
                    JsonPrimitive(value.content)
                } else value
            })
            runCatching { json.decodeFromJsonElement<T>(normalized) }.getOrNull()
        }
        if (valid.isEmpty() && items.isNotEmpty()) throw BusResponseException("公交数据无法识别")
        return valid
    }

    fun stations(text: String) = items<StationDto>(text)
        .filter { it.stationId.isNotBlank() && it.stationName.isNotBlank() }.distinctBy { it.stationId }

    fun routes(text: String) = items<RouteDto>(text)

    fun match(routes: List<RouteDto>, segmentId: String, routeId: String): RouteDto? {
        if (segmentId.isNotBlank()) {
            routes.firstOrNull { it.segmentId == segmentId }?.let { return it }
        }
        // Never select a bus going in the opposite direction when both sides supply a segment ID.
        return routes.singleOrNull {
            it.routeId == routeId && (segmentId.isBlank() || it.segmentId.isBlank())
        }
    }
}
