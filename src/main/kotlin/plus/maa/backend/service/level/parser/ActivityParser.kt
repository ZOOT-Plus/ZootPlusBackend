package plus.maa.backend.service.level.parser

import plus.maa.backend.repository.entity.ArkLevel
import plus.maa.backend.repository.entity.gamedata.ArkTilePos
import plus.maa.backend.service.level.ArkGameDataHolder
import plus.maa.backend.service.level.ArkLevelType

class ActivityParser(
    private val dataHolder: ArkGameDataHolder,
) : ArkLevelParser {
    override fun supportType(type: ArkLevelType): Boolean {
        return ArkLevelType.ACTIVITIES == type
    }

    override fun parseLevel(level: ArkLevel, tilePos: ArkTilePos): ArkLevel? {
        level.catOne = ArkLevelType.ACTIVITIES.display

        val stage = dataHolder.findStage(level.levelId!!, tilePos.code, tilePos.stageId!!)
        level.catTwo = stage?.zoneId
            ?.let { dataHolder.findActivityByZoneId(it) }
            ?.name ?: ""
        return level
    }
}
