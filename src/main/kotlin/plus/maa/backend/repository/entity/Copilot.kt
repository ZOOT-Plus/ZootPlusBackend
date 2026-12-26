package plus.maa.backend.repository.entity

import kotlinx.serialization.Serializable

object Copilot {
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
