package plus.maa.backend.controller.request.copilot

import kotlinx.serialization.json.encodeToJsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import plus.maa.backend.config.SerializationConfig
import plus.maa.backend.service.model.CopilotSetStatus
import tools.jackson.databind.json.JsonMapper

/** kotlinx 解析请求，SpringDoc 按 Jackson 注解生成客户端，两者的类型判别值必须一致。 */
class CopilotCUDRequestSerializationTest {
    private val json = SerializationConfig().kotlinJson()
    private val jackson = JsonMapper.builder().build()

    @Test
    fun bothCodecsAgreeOnRequestTypesAndFields() {
        val cases = mapOf<String, CopilotCUDRequest>(
            """{"type":"PRTS","content":"{}","id":7,"status":"PUBLIC"}""" to PrtsCUDRequest("{}", 7, CopilotSetStatus.PUBLIC),
            """{"type":"VIDEO","content":"c","id":8,"status":"PRIVATE"}""" to VideoCUDRequest("c", 8, CopilotSetStatus.PRIVATE),
        )
        for ((body, request) in cases) {
            assertEquals(request, json.decodeFromString<CopilotCUDRequest>(body))
            assertEquals(request, jackson.readValue(body, CopilotCUDRequest::class.java))
            val expected = json.parseToJsonElement(body)
            assertEquals(expected, json.encodeToJsonElement(request))
            assertEquals(expected, json.parseToJsonElement(jackson.writeValueAsString(request)))
        }
    }

    @Test
    fun missingOrNullDiscriminatorDefaultsToPrtsWithoutSettingVisibility() {
        for (body in listOf("""{"content":"{}","id":1}""", """{"type":null,"content":"{}","id":1}""")) {
            assertEquals(PrtsCUDRequest("{}", 1), json.decodeFromString<CopilotCUDRequest>(body))
        }
    }
}
