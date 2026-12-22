package plus.maa.backend.controller.request.copilot

import kotlinx.serialization.json.encodeToJsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import plus.maa.backend.common.serialization.httpJson
import plus.maa.backend.service.model.CopilotSetStatus

class CopilotCUDRequestSerializationTest {
    private val json = httpJson

    @Test
    fun requestTypesAndFieldsRoundTrip() {
        val cases = mapOf<String, CopilotCUDRequest>(
            """{"type":"PRTS","content":"{}","id":7,"status":"PUBLIC"}""" to PrtsCUDRequest("{}", 7, CopilotSetStatus.PUBLIC),
            """{"type":"VIDEO","content":"c","id":8,"status":"PRIVATE"}""" to VideoCUDRequest("c", 8, CopilotSetStatus.PRIVATE),
        )
        for ((body, request) in cases) {
            assertEquals(request, json.decodeFromString<CopilotCUDRequest>(body))
            val expected = json.parseToJsonElement(body)
            assertEquals(expected, json.encodeToJsonElement(request))
        }
    }

    @Test
    fun missingOrNullDiscriminatorDefaultsToPrtsWithoutSettingVisibility() {
        for (body in listOf("""{"content":"{}","id":1}""", """{"type":null,"content":"{}","id":1}""")) {
            assertEquals(PrtsCUDRequest("{}", 1), json.decodeFromString<CopilotCUDRequest>(body))
        }
    }
}
