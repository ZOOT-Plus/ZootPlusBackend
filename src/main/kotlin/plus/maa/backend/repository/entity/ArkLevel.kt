package plus.maa.backend.repository.entity

import java.time.LocalDateTime

data class ArkLevel(
    val id: Long? = null,
    val levelId: String? = null,
    val stageId: String? = null,
    // 地图文件的 blob SHA，不是仓库提交的 SHA。
    val sha: String = "",
    // 关卡类型，如主题曲、活动关卡。
    var catOne: String? = null,
    // 章节或活动名，如怒号光明、寻昼行动。
    var catTwo: String? = null,
    // 展示编号，如 7-18、FC-1，可能含难度后缀。
    var catThree: String? = null,
    val name: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    // 开放状态由服务端推断。
    var isOpen: Boolean? = null,
    // 服务端判定关闭的时间，不是官方结束时间。
    var closeTime: LocalDateTime? = null,
) {
    companion object {
        val EMPTY: ArkLevel = ArkLevel()
    }
}
