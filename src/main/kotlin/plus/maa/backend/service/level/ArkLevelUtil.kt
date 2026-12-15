package plus.maa.backend.service.level

import java.util.regex.Pattern

object ArkLevelUtil {
    private val NOT_KEY_INFO: Pattern = Pattern.compile(
        // 忽略难度、前导零和关卡序号，使同系列的关卡可以匹配。
        "^level_|^easy_|^hard_|^tough_|^main_|season_|(?<!\\d)0+(?=\\d)|[-_]+[^-_]+($|[-_]+\\D+$)",
    )

    /** 从 stageId 或 seasonId 提取系列标识，如 act11d0、crisis_v2_1。 */
    fun getKeyInfoById(id: String?): String {
        if (id == null) {
            return ""
        }
        return NOT_KEY_INFO.matcher(id).replaceAll("")
    }
}
