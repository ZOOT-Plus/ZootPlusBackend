package plus.maa.backend.service.level

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LevelCachePolicyTest {
    private val version = "0dffa3500000000000000000000000ab"

    private fun control(v: String? = version, query: String? = "v=$version", lite: Boolean = false, withSize: Boolean = false) =
        LevelCachePolicy.cacheControl(v, version, query, lite, withSize)

    @Test
    fun nonCanonicalBooleanSpellingsFallBackToShortCache() {
        // Spring 能把 1、on、yes 等解析为布尔值，但 WAF 视为不同缓存键。
        listOf(
            "v=$version&lite=1" to true,
            "v=$version&lite=on" to true,
            "v=$version&lite=yes" to true,
            "v=$version&lite=TRUE" to true,
            "v=$version&lite=0" to false,
            "v=$version&lite=off" to false,
            "v=$version&withSize=1" to false,
        ).forEach { (query, lite) ->
            assertEquals(
                LevelCachePolicy.SHORT,
                LevelCachePolicy.cacheControl(version, version, query, lite, false),
                "非规范布尔写法不应进入 immutable 通道：$query",
            )
        }
    }

    @Test
    fun canonicalQueryOmitsFalseSwitches() {
        assertEquals("v=$version", LevelCachePolicy.canonicalQuery(version, lite = false, withSize = false))
        assertEquals("v=$version&lite=true", LevelCachePolicy.canonicalQuery(version, lite = true, withSize = false))
        assertEquals("v=$version&withSize=true", LevelCachePolicy.canonicalQuery(version, lite = false, withSize = true))
        assertEquals(
            "v=$version&lite=true&withSize=true",
            LevelCachePolicy.canonicalQuery(version, lite = true, withSize = true),
            "顺序固定为 v → lite → withSize",
        )
    }

    @Test
    fun canonicalQueryIsImmutable() {
        val current = control(query = "v=$version")
        assertTrue(current == LevelCachePolicy.IMMUTABLE, "实际：$current")
    }

    @Test
    fun malformedOrUnknownVersionFallsBackToShortCache() {
        val malformed = listOf(
            "",
            "00000000000000000000000000000000",
            "0dffa3500000000000000000000000a", // 少一位
            "0dffa3500000000000000000000000abb", // 多一位
            "0dffa3500000000000000000000000ag",
            "0DFFA3500000000000000000000000AB",
            "$version-extra",
            "x$version",
        )

        malformed.forEach { v ->
            assertEquals(
                LevelCachePolicy.SHORT,
                control(v = v, query = "v=$v"),
                "v=$v 不应进入 immutable 通道",
            )
            assertFalse(LevelCachePolicy.isImmutableHit(v, version, "v=$v", lite = false, withSize = false))
        }
    }

    @Test
    fun missingVersionFallsBackToShortCache() {
        assertEquals(LevelCachePolicy.SHORT, control(v = null, query = null))
        assertEquals(LevelCachePolicy.SHORT, control(v = null, query = ""))
        assertFalse(LevelCachePolicy.isImmutableHit(null, version, null, lite = false, withSize = false))
    }

    @Test
    fun equivalentButNonCanonicalWritingsGetShortCache() {
        val nonCanonical = listOf(
            "lite=$version",
            "v=$version&lite=false",
            "v=$version&lite=1",
            "lite=true&v=$version",
            "v=$version&lite=true&withSize=false",
            "v=$version&withSize=true&lite=true",
            "v=$version&",
            "v=$version%20", // 尾随空白
        )

        nonCanonical.forEach { query ->
            val lite = query.contains("lite=true")
            val withSize = query.contains("withSize=true")
            assertEquals(
                LevelCachePolicy.SHORT,
                LevelCachePolicy.cacheControl(version, version, query, lite, withSize),
                "非规范写法不应进入 immutable 通道：$query",
            )
        }
    }

    @Test
    fun canonicalWritingsRemainImmutable() {
        listOf(
            Triple("v=$version", false, false),
            Triple("v=$version&lite=true", true, false),
            Triple("v=$version&withSize=true", false, true),
            Triple("v=$version&lite=true&withSize=true", true, true),
        ).forEach { (query, lite, withSize) ->
            assertEquals(
                LevelCachePolicy.IMMUTABLE,
                LevelCachePolicy.cacheControl(version, version, query, lite, withSize),
                "规范写法应进入 immutable 通道：$query",
            )
        }
    }

    @Test
    fun unknownVersionStillReturnsShortCacheNotImmutable() {
        assertEquals(LevelCachePolicy.SHORT, control(v = "a".repeat(32), query = "v=${"a".repeat(32)}"))
    }
}
