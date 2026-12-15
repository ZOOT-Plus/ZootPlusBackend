package plus.maa.backend.controller.request.copilot

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import plus.maa.backend.service.model.CopilotSetStatus
import tools.jackson.databind.json.JsonMapper

/** kotlinx 解析请求，SpringDoc 按 Jackson 注解生成客户端，两者的类型判别值必须一致。 */
class CopilotCUDRequestSerializationTest {
    @OptIn(ExperimentalSerializationApi::class)
    private val ktx: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
        namingStrategy = JsonNamingStrategy.SnakeCase
    }

    private val jackson = JsonMapper.builder().build()

    @Test
    fun `kotlinx decodes PRTS discriminator to PrtsCUDRequest`() {
        val req: CopilotCUDRequest = ktx.decodeFromString(
            """{"type":"PRTS","content":"{}","id":7,"status":"PUBLIC"}""",
        )
        assertTrue(req is PrtsCUDRequest)
        assertEquals("{}", req.content)
        assertEquals(7L, req.id)
    }

    @Test
    fun `kotlinx decodes VIDEO discriminator to VideoCUDRequest`() {
        val req: CopilotCUDRequest = ktx.decodeFromString(
            """{"type":"VIDEO","content":"{}","id":8}""",
        )
        assertTrue(req is VideoCUDRequest)
        assertEquals(8L, req.id)
        assertEquals(CopilotSetStatus.PUBLIC, req.status)
    }

    @Test
    fun `kotlinx encodes discriminator and snake_case fields`() {
        val json = ktx.encodeToString(
            CopilotCUDRequest.serializer(),
            VideoCUDRequest(content = "c", id = 3, status = CopilotSetStatus.PRIVATE),
        )
        assertTrue(json.contains("""type":"VIDEO"""), json)
        assertTrue(json.contains("""status":"PRIVATE"""), json)
    }

    @Test
    fun `kotlinx defaults missing type discriminator to PRTS for old-client compatibility`() {
        val req: CopilotCUDRequest = ktx.decodeFromString(
            """{"content":"{}","id":1,"status":"PUBLIC"}""",
        )
        assertTrue(req is PrtsCUDRequest)
        assertEquals("{}", req.content)
        assertEquals(1L, req.id)
    }

    @Test
    fun `kotlinx treats explicit null type discriminator as PRTS`() {
        val req: CopilotCUDRequest = ktx.decodeFromString(
            """{"type":null,"content":"{}","id":2}""",
        )
        assertTrue(req is PrtsCUDRequest)
    }

    @Test
    fun `jackson decodes PRTS discriminator to PrtsCUDRequest`() {
        val req = jackson.readValue(
            """{"type":"PRTS","content":"{}","id":7,"status":"PUBLIC"}""",
            CopilotCUDRequest::class.java,
        )
        assertTrue(req is PrtsCUDRequest)
        assertEquals(7L, req.id)
    }

    @Test
    fun `jackson decodes VIDEO discriminator to VideoCUDRequest`() {
        val req = jackson.readValue(
            """{"type":"VIDEO","content":"{}","id":8,"status":"PUBLIC"}""",
            CopilotCUDRequest::class.java,
        )
        assertTrue(req is VideoCUDRequest)
        assertEquals(8L, req.id)
    }

    @Test
    fun `jackson encodes discriminator`() {
        val json = jackson.writeValueAsString(
            PrtsCUDRequest(content = "c", id = 3, status = CopilotSetStatus.PRIVATE),
        )
        assertTrue(json.contains("""type":"PRTS"""), json)
    }
}
