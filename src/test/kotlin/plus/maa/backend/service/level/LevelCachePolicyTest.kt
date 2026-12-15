package plus.maa.backend.service.level

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LevelCachePolicyTest {
    private val version = "0dffa3500000000000000000000000ab"

    @Test
    fun onlyCanonicalSwitchOrderAndSpellingAllowImmutableCaching() {
        fun control(query: String, lite: Boolean = false, size: Boolean = false) =
            LevelCachePolicy.cacheControl(version, version, query, lite, size)

        assertEquals(LevelCachePolicy.IMMUTABLE, control("v=$version"))
        assertEquals(LevelCachePolicy.IMMUTABLE, control("v=$version&lite=true", lite = true))
        assertEquals(LevelCachePolicy.IMMUTABLE, control("v=$version&withSize=true", size = true))
        assertEquals(LevelCachePolicy.IMMUTABLE, control("v=$version&lite=true&withSize=true", lite = true, size = true))

        for (query in listOf("v=$version&lite=false", "v=$version&", "v=$version%20", "lite=$version")) {
            assertEquals(LevelCachePolicy.SHORT, control(query), query)
        }
        for (value in listOf("1", "on", "yes", "TRUE")) {
            assertEquals(LevelCachePolicy.SHORT, control("v=$version&lite=$value", lite = true), value)
        }
        assertEquals(LevelCachePolicy.SHORT, control("lite=true&v=$version", lite = true))
        assertEquals(LevelCachePolicy.SHORT, control("v=$version&withSize=true&lite=true", lite = true, size = true))
    }

    @Test
    fun missingOrMalformedVersionsNeverAllowImmutableCaching() {
        assertEquals(LevelCachePolicy.SHORT, LevelCachePolicy.cacheControl(null, version, null, false, false))
        for (value in listOf("", version.dropLast(1), version + "a", version.uppercase(), "g".repeat(32))) {
            assertEquals(LevelCachePolicy.SHORT, LevelCachePolicy.cacheControl(value, value, "v=$value", false, false), value)
        }
    }
}
