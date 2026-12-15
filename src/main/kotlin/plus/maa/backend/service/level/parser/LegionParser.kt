package plus.maa.backend.service.level.parser

import io.github.oshai.kotlinlogging.KotlinLogging
import plus.maa.backend.repository.entity.ArkLevel
import plus.maa.backend.repository.entity.gamedata.ArkTilePos
import plus.maa.backend.service.level.ArkGameDataHolder
import plus.maa.backend.service.level.ArkLevelType

private val log = KotlinLogging.logger { }

class LegionParser(
    private val dataHolder: ArkGameDataHolder,
) : ArkLevelParser {
    override fun supportType(type: ArkLevelType): Boolean {
        return ArkLevelType.LEGION == type
    }

    override fun parseLevel(level: ArkLevel, tilePos: ArkTilePos): ArkLevel? {
        level.catOne = ArkLevelType.LEGION.display

        val stage = dataHolder.findStage(level.levelId!!, tilePos.code, tilePos.stageId!!)
        if (stage == null) {
            log.error { "[PARSER]保全派驻关卡未找到stage信息: ${level.levelId}" }
            return null
        }

        val catTwo: String = dataHolder.findTower(stage.zoneId)?.name ?: ""

        level.catTwo = catTwo
        level.catThree = tilePos.code
        return level
    }
}
