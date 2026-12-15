package plus.maa.backend.service.sensitiveword

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.core.io.ByteArrayResource
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.serialization.defaultJson
import plus.maa.backend.config.external.MaaCopilotProperties
import kotlin.test.assertEquals

class SensitiveWordServiceTest {
    private val properties = MaaCopilotProperties()
    private val service = SensitiveWordService(
        mockk {
            every { getResource(properties.sensitiveWord.path) } returns ByteArrayResource("jb".toByteArray())
            every { getResource(properties.sensitiveWord.whitelistPath) } returns ByteArrayResource("BV[a-zA-Z0-9]{10}".toByteArray())
        },
        properties,
        defaultJson,
    )

    @Test
    fun `word in blacklist should trigger an exception`() {
        val error = assertThrows(MaaResultException::class.java) { service.validate("jb") }
        assertEquals(MaaStatusCode.SENSITIVE_WORD, error.status)
    }

    @Test
    fun `word in whitelist should not trigger an exception`() {
        assertDoesNotThrow { service.validate("https://www.bilibili.com/video/BVjbjbjbjbjb/") }
    }
}
