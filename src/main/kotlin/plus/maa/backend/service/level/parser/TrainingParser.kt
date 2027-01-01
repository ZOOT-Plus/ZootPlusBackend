package plus.maa.backend.service.level.parser

import plus.maa.backend.repository.entity.ArkLevel
import plus.maa.backend.repository.entity.gamedata.ArkTilePos
import plus.maa.backend.service.level.ArkGameDataHolder
import plus.maa.backend.service.level.ArkLevelType

class TrainingParser(
    private val dataHolder: ArkGameDataHolder,
) : ArkLevelParser {
    override fun supportType(type: ArkLevelType): Boolean = ArkLevelType.TRAINING == type

    override fun parseLevel(level: ArkLevel, tilePos: ArkTilePos): ArkLevel? {
        level.catOne = ArkLevelType.TRAINING.display
        val levelId = level.levelId ?: return null
        val stageId = tilePos.stageId ?: return null
        val stage = dataHolder.findStage(levelId, tilePos.code, stageId) ?: return null
        fun zoneName(): String? = dataHolder.findZone(levelId, tilePos.code, stageId)
            ?.let { "${it.zoneNameFirst.orEmpty()} ${it.zoneNameSecond.orEmpty()}".trim() }
            ?.takeIf { it.isNotBlank() }

        // 主线章节也可能关联活动（如第十四章），保持与 MainlineParser 相同的章节名。
        // 地图数据先于章节/活动数据发布时，暂不落库，避免空分组因 SHA 去重永远不再更新。
        val activityName = dataHolder.findActivityByZoneId(stage.zoneId)?.name?.takeIf { it.isNotBlank() }
        val name = when {
            stage.zoneId.startsWith("main_") -> zoneName()

            // 活动区域先于活动表到达时，不要将区域的双语名称固化为活动名。
            stage.zoneId.startsWith("act") -> activityName

            else -> activityName ?: zoneName()
        } ?: return null

        level.catTwo = name
        return level
    }
}
