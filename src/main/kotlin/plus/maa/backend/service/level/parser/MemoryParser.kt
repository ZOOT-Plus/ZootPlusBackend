package plus.maa.backend.service.level.parser

import io.github.oshai.kotlinlogging.KotlinLogging
import plus.maa.backend.repository.entity.ArkLevel
import plus.maa.backend.repository.entity.gamedata.ArkTilePos
import plus.maa.backend.service.level.ArkGameDataHolder
import plus.maa.backend.service.level.ArkLevelType
import java.util.Locale

private val log = KotlinLogging.logger { }

class MemoryParser(
    private val dataHolder: ArkGameDataHolder,
) : ArkLevelParser {
    override fun supportType(type: ArkLevelType): Boolean = ArkLevelType.MEMORY == type

    override fun parseLevel(level: ArkLevel, tilePos: ArkTilePos): ArkLevel? {
        level.catOne = ArkLevelType.MEMORY.display

        val chIdSplit =
            level
                .stageId!!
                .split("_".toRegex())
                .dropLastWhile { it.isEmpty() }
                .toTypedArray() // 例如 mem_aurora_1
        if (chIdSplit.size != 3) {
            log.error { "[PARSER]悖论模拟关卡stageId异常: ${level.stageId}, level: ${level.levelId}" }
            return null
        }
        val chId = chIdSplit[1]
        val character = dataHolder.findCharacter(chId)
        if (character == null) {
            log.error { "[PARSER]悖论模拟关卡未找到角色信息: ${level.stageId}, level: ${level.levelId}" }
            return null
        }

        level.catTwo = parseProfession(character.profession)
        level.catThree = character.name

        return level
    }

    private fun parseProfession(professionId: String): String = when (professionId.lowercase(Locale.getDefault())) {
        "medic" -> "医疗"
        "special" -> "特种"
        "warrior" -> "近卫"
        "sniper" -> "狙击"
        "tank" -> "重装"
        "caster" -> "术师"
        "pioneer" -> "先锋"
        "support" -> "辅助"
        else -> "未知"
    }
}
