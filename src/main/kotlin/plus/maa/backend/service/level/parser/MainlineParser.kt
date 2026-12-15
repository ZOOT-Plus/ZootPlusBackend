package plus.maa.backend.service.level.parser

import org.springframework.util.ObjectUtils
import plus.maa.backend.repository.entity.ArkLevel
import plus.maa.backend.repository.entity.gamedata.ArkTilePos
import plus.maa.backend.repository.entity.gamedata.ArkZone
import plus.maa.backend.service.level.ArkGameDataHolder
import plus.maa.backend.service.level.ArkLevelType
import java.util.Locale

class MainlineParser(
    private val dataHolder: ArkGameDataHolder,
) : ArkLevelParser {
    override fun supportType(type: ArkLevelType): Boolean = ArkLevelType.MAINLINE == type

    override fun parseLevel(level: ArkLevel, tilePos: ArkTilePos): ArkLevel? {
        level.catOne = ArkLevelType.MAINLINE.display

        val chapterLevelId =
            level
                .levelId!!
                .split("/".toRegex())
                .dropLastWhile { it.isEmpty() }
                .toTypedArray()[2]
        val chapterStrSplit =
            chapterLevelId.split("_".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()
        val diff = parseDifficulty(chapterStrSplit[1])
        // 难度和编号之间可能还有其他字段，如 level_easy_sub_09-1-1。
        val stageCodeEncoded =
            chapterStrSplit[chapterStrSplit.size - 1]
        val chapterStr =
            stageCodeEncoded.split("-".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()[0]
        val chapter = chapterStr.toInt()

        val zone = dataHolder.findZone(level.levelId, tilePos.code, tilePos.stageId!!) ?: return null

        val catTwo = parseZoneName(zone)
        level.catTwo = catTwo

        val catThreeEx = if ((chapter >= 9)) String.format("（%s）", diff) else ""
        level.catThree += catThreeEx

        return level
    }

    private fun parseDifficulty(diff: String): String = when (diff.lowercase(Locale.getDefault())) {
        "easy" -> "简单"
        "tough" -> "磨难"
        else -> "标准"
    }

    private fun parseZoneName(zone: ArkZone): String {
        val builder = StringBuilder()
        if (!ObjectUtils.isEmpty(zone.zoneNameFirst)) {
            builder.append(zone.zoneNameFirst)
        }
        builder.append(" ")
        if (!ObjectUtils.isEmpty(zone.zoneNameSecond)) {
            builder.append(zone.zoneNameSecond)
        }
        return builder.toString().trim { it <= ' ' }
    }
}
