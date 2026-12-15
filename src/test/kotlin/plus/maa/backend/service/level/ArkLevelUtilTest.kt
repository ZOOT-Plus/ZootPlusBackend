package plus.maa.backend.service.level

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ArkLevelUtilTest {
    @Test
    fun stageVariantsShareTheSameActivityKey() {
        val groups = mapOf(
            "rune_9" to listOf("level_rune_09-01", "level_rune_09-02"),
            "crisis_v2_1" to listOf("level_crisis_v2_01-07", "crisis_v2_season_1_1"),
            "a1" to listOf("a001_01_perm", "a001_ex05"),
            "act11d0" to listOf("act11d0_ex08#f#", "act11d0_s02"),
            "act11mini" to listOf("act11mini_03#f#", "act11mini_04"),
            "act17side" to listOf("act17side_01", "act17side_s01_a", "act17side_01_rep", "act17side_02_perm"),
        )
        for ((expected, ids) in groups) {
            for (id in ids) assertEquals(expected, ArkLevelUtil.getKeyInfoById(id), id)
        }
    }
}
