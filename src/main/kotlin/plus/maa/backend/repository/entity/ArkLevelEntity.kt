package plus.maa.backend.repository.entity

import java.time.LocalDateTime

data class ArkLevelEntity(
    var id: Long = 0,
    var levelId: String? = null,
    var stageId: String? = null,
    var sha: String = "",
    var catOne: String? = null,
    var catTwo: String? = null,
    var catThree: String? = null,
    var name: String? = null,
    var width: Int = 0,
    var height: Int = 0,
    var isOpen: Boolean? = null,
    var closeTime: LocalDateTime? = null,
    /** lite 窗口使用的同步时间，null 表示旧数据尚未回填。 */
    var updatedAt: LocalDateTime? = LocalDateTime.now(),
) {
    companion object {
        val EMPTY: ArkLevelEntity
            get() = ArkLevelEntity(sha = "", width = 0, height = 0)
    }
}
