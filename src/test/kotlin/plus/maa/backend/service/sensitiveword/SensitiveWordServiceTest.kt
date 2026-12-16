package plus.maa.backend.service.sensitiveword

import org.junit.jupiter.api.Test
import org.springframework.core.io.DefaultResourceLoader
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.serialization.defaultJson
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.entity.Copilot
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SensitiveWordServiceTest {
    private val service = SensitiveWordService(DefaultResourceLoader(), MaaCopilotProperties(), defaultJson)

    private inline fun <reified T> assertBlocked(value: T, matches: String) {
        val error = assertFailsWith<MaaResultException> { service.validate(value) }
        assertEquals(MaaStatusCode.SENSITIVE_WORD, error.status)
        assertEquals("包含敏感词：[$matches]", error.message)
    }

    @Test
    fun `video IDs are exempt but not the surrounding text or other paths`() {
        service.validate("视频：https://b23.tv/A1sb2XY")
        service.validate("b23.tv/sb 和 https://www.bilibili.com/video/BVjbjbjbjbjb/")
        assertBlocked("https://b23.tv/sb 你sb", "sb")
        assertBlocked("https://b23.tv/sb/jb", "jb")
        assertBlocked("https://b23.tv/sb?text=jb", "jb")
        assertBlocked("https://fakeb23.tv/sb", "sb")
        assertBlocked("https://example.org/sb", "sb")
    }

    @Test
    fun `ASCII terms do not match inside words or identifiers`() {
        service.validate("usb接口 this book BV1jb2345678 sb123")
        assertBlocked("你sb！s.b 和 j b", "sb, s.b, j b")
    }

    @Test
    fun `whitelist separates rather than joins text`() {
        service.validate("国万国峰会峰")
        service.validate("国 https://creativecommons.org/licenses/by-nc-sa/4.0/ 峰")
        assertBlocked("万国峰会 国。峰", "国。峰")
    }

    @Test
    fun `slash and parentheses are significant`() {
        service.validate("s/b s(b) , 单独的逗号")
        assertBlocked(",()", ",()")
    }

    @Test
    fun `copilot documents follow the same rules as comments`() {
        service.validate<Copilot.Doc?>(null)
        service.validate(Copilot.Doc("作业", details = "https://b23.tv/sb"))
        assertBlocked(Copilot.Doc("作业", details = "https://b23.tv/sb 你jb"), "jb")
    }

    @Test
    fun `custom rules keep the first shortest non-overlapping hits`() {
        val custom = SensitiveWordMatcher(listOf("甲乙", "甲乙丙", "乙丙", "丙丁"), listOf("例外[0-9]+甲乙"))
        assertEquals(listOf("甲乙", "丙丁", "甲乙"), custom.findAll("例外1甲乙 甲乙丙丁 甲乙"))
        assertEquals(listOf("甲乙"), SensitiveWordMatcher(listOf("甲乙"), emptyList()).findAll("甲乙"))
    }
}
