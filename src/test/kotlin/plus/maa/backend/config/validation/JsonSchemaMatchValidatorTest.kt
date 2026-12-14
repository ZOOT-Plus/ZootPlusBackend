package plus.maa.backend.config.validation

import jakarta.validation.Validation
import org.junit.jupiter.api.Test
import plus.maa.backend.controller.request.copilot.PrtsCUDRequest
import plus.maa.backend.controller.request.copilot.VideoCUDRequest
import kotlin.test.assertContains
import kotlin.test.assertTrue

class JsonSchemaMatchValidatorTest {
    @Test
    fun `both schemas validate required fields and report malformed JSON locations`() {
        Validation.buildDefaultValidatorFactory().use { factory ->
            val validator = factory.validator
            val common = """"stage_name":"1-7","doc":{"title":"test","details":"test"}"""
            val prts = PrtsCUDRequest("""{$common,"minimum_required":"v6.0.0"}""")
            val video = VideoCUDRequest("""{$common,"video_url":"https://www.bilibili.com/video/test"}""")
            assertTrue(validator.validate(prts).isEmpty())
            assertTrue(validator.validate(video).isEmpty())
            assertTrue(validator.validate(prts.copy(content = video.content)).isNotEmpty())
            assertTrue(validator.validate(video.copy(content = prts.content)).isNotEmpty())

            val malformed = "{\n!"
            for (request in listOf(prts.copy(content = malformed), video.copy(content = malformed))) {
                assertContains(validator.validate(request).single().message, Regex("第 2 行 第 [0-9]+ 列"))
            }
        }
    }
}
