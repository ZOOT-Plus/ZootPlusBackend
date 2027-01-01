package plus.maa.backend.service.level.parser

import plus.maa.backend.repository.entity.ArkLevel
import plus.maa.backend.repository.entity.gamedata.ArkTilePos
import plus.maa.backend.service.level.ArkGameDataHolder
import plus.maa.backend.service.level.ArkLevelType

class TrainingParser(
    private val dataHolder: ArkGameDataHolder,
) : ArkLevelParser {
    override fun supportType(type: ArkLevelType): Boolean = ArkLevelType.TRAINING == type

    override fun parseLevel(level: ArkLevel, tilePos: ArkTilePos): ArkLevel {
        level.catOne = ArkLevelType.TRAINING.display
        val stage = dataHolder.findStage(level.levelId!!, tilePos.code, tilePos.stageId!!)
        val zone = stage?.let { dataHolder.findZone(level.levelId, tilePos.code, tilePos.stageId) }
        // 训练关既存在于主线章节，也可能属于活动；分组信息缺失不应丢弃已有地图。
        level.catTwo = stage?.zoneId?.let(dataHolder::findActivityByZoneId)?.name
            ?: zone?.let { "${it.zoneNameFirst.orEmpty()} ${it.zoneNameSecond.orEmpty()}".trim() }
            ?: ""
        return level
    }
}
