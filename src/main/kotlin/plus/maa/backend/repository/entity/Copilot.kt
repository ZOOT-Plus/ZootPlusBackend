package plus.maa.backend.repository.entity

import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import plus.maa.backend.service.model.CommentStatus
import plus.maa.backend.service.model.CopilotSetStatus
import java.time.LocalDateTime

@Serializable
class Copilot(
    var id: String? = null,
    var copilotId: Long? = null,
    var stageName: String? = null,
    var uploaderId: String? = null,
    var views: Long = 0L,
    var ratingLevel: Int = 0,
    // 好评率，0.1 对应半星。
    var ratingRatio: Double = 0.0,
    var likeCount: Long = 0,
    var dislikeCount: Long = 0,
    var hotScore: Double = 0.0,
    var difficulty: Int = 0,
    var minimumRequired: String? = null,
    var opers: List<Operators>? = null,
    var groups: List<Groups>? = null,
    var actions: List<Action>? = null,
    var doc: Doc?,
    @Contextual
    var firstUploadTime: LocalDateTime? = null,
    // 最近一次上传或编辑时间。
    @Contextual
    var uploadTime: LocalDateTime? = null,
    var content: String? = null,
    /** 旧作业未指定可见性时视为公开。 */
    var status: CopilotSetStatus = CopilotSetStatus.PUBLIC,
    @Transient
    var commentStatus: CommentStatus? = CommentStatus.ENABLED,
    @Transient
    var delete: Boolean = false,
    @Transient
    var deleteTime: LocalDateTime? = null,
    @Transient
    var notification: Boolean? = null,
) {
    @Serializable
    data class OperationGroup(
        var name: String? = null,
        var skill: Int = 1,
        var skillUsage: Int = 0,
    )

    @Serializable
    data class Operators(
        var name: String,
        var skill: Int = 1,
        var skillUsage: Int = 0,
        var requirements: Requirements = Requirements(),
    ) {
        @Serializable
        data class Requirements(
            // 0 表示无精英化要求。
            var elite: Int = 0,
            var level: Int = 0,
            var skillLevel: Int = 0,
            var module: Int = 0,
            var potentiality: Int = 0,
        )
    }

    @Serializable
    data class Groups(
        var name: String? = null,
        val opers: List<OperationGroup>? = null,
        var operators: List<String>? = null,
    )

    @Serializable
    data class Action(
        var type: String? = "Deploy",
        var kills: Int? = 0,
        var costs: Int? = 0,
        var costChanges: Int? = 0,
        var cooling: Int? = -1,
        var name: String? = null,
        var location: Array<Int>?,
        // 朝向可用中文或英文。
        var direction: String? = "None",
        // SkillUsage 动作必须指定。
        var skillUsage: Int? = 0,
        var preDelay: Int? = 0,
        var postDelay: Int? = 0,
        var timeout: Int? = 0,
        var doc: String? = "",
        var docColor: String? = "Gray",
    )

    @Serializable
    data class Doc(
        var title: String,
        var titleColor: String? = "Gray",
        var details: String? = "",
        var detailsColor: String? = "Gray",
    )
}
