package plus.maa.backend.service.level.parser

import org.junit.jupiter.api.Test
import plus.maa.backend.repository.entity.gamedata.ArkStage
import plus.maa.backend.repository.entity.gamedata.ArkTilePos
import plus.maa.backend.repository.entity.gamedata.ArkZone
import plus.maa.backend.service.level.ArkGameDataHolder
import plus.maa.backend.service.level.ArkLevelParserDelegate
import kotlin.test.assertEquals

class MainlineParserTest {
    @Test
    fun `difficulty label distinguishes stages sharing a code`() {
        assertEquals("15-6（标准）", parseCatThree("obt/main/level_main_15-05", "main_15-05", "15-6"))
        assertEquals("15-6（险地）", parseCatThree("obt/main/level_main_15-05", "main_15-05#s", "15-6"))
        assertEquals("14-6（简单）", parseCatThree("obt/main/level_easy_14-05", "easy_14-05", "14-6"))
        assertEquals("14-6（磨难）", parseCatThree("obt/main/level_tough_14-05", "tough_14-05", "14-6"))
        assertEquals("1-7", parseCatThree("obt/main/level_main_01-07", "main_01-07", "1-7"))
    }

    private fun parseCatThree(levelId: String, stageId: String, code: String): String? {
        val holder = ArkGameDataHolder(
            stageMap = mapOf(stageId to ArkStage(levelId = levelId, zoneId = "zone", stageId = stageId, code = code)),
            zoneMap = mapOf("zone" to ArkZone(zoneID = "zone", zoneNameFirst = "章节", zoneNameSecond = null)),
            zoneActivityMap = emptyMap(),
            arkCharacterMap = emptyMap(),
            arkTowerMap = emptyMap(),
            arkCrisisV2InfoMap = emptyMap(),
        )
        val tilePos = ArkTilePos(code = code, levelId = levelId, stageId = stageId, name = "关卡")
        return ArkLevelParserDelegate(holder).parseLevel(tilePos, "sha")?.catThree
    }
}
