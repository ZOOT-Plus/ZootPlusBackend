package plus.maa.backend.controller.request.copilot

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** 旧客户端不传 type，而 kotlinx 的 sealed 多态反序列化要求判别字段。 */
@OptIn(InternalSerializationApi::class, ExperimentalSerializationApi::class)
object CopilotCUDRequestSerializer : KSerializer<CopilotCUDRequest> {
    override val descriptor: SerialDescriptor =
        buildSerialDescriptor("plus.maa.backend.controller.request.copilot.CopilotCUDRequest", PolymorphicKind.SEALED)

    override fun deserialize(decoder: Decoder): CopilotCUDRequest {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("CopilotCUDRequest 仅支持从 JSON 反序列化")
        val element: JsonElement = jsonDecoder.decodeJsonElement()
        val obj = element as? JsonObject
            ?: throw SerializationException("CopilotCUDRequest 请求体必须是 JSON 对象")
        val typeElement = obj["type"]
        val type = when {
            typeElement == null || typeElement is JsonNull -> "PRTS"
            else -> typeElement.jsonPrimitive.content
        }
        val subSerializer = when (type) {
            "PRTS" -> PrtsCUDRequest.serializer()
            "VIDEO" -> VideoCUDRequest.serializer()
            else -> throw SerializationException("未知的作业类型: $type")
        }
        // 子类型序列化器忽略多余的 type 字段 (ignoreUnknownKeys)
        return jsonDecoder.json.decodeFromJsonElement(subSerializer, obj)
    }

    override fun serialize(encoder: Encoder, value: CopilotCUDRequest) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("CopilotCUDRequest 仅支持序列化为 JSON")
        val (subObj, typeName) = when (value) {
            is PrtsCUDRequest ->
                jsonEncoder.json.encodeToJsonElement(PrtsCUDRequest.serializer(), value).jsonObject to "PRTS"

            is VideoCUDRequest ->
                jsonEncoder.json.encodeToJsonElement(VideoCUDRequest.serializer(), value).jsonObject to "VIDEO"
        }
        val merged = buildJsonObject {
            put("type", JsonPrimitive(typeName))
            subObj.forEach { (k, v) -> if (k != "type") put(k, v) }
        }
        jsonEncoder.encodeJsonElement(merged)
    }
}
