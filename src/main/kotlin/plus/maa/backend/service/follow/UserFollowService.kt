package plus.maa.backend.service.follow

import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.Page
import plus.maa.backend.common.PageRequest
import plus.maa.backend.controller.response.user.FollowStatusInfo
import plus.maa.backend.controller.response.user.MaaUserInfo
import plus.maa.backend.controller.response.user.RelationType
import plus.maa.backend.repository.UserRepository
import plus.maa.backend.repository.UserWithRelation
import plus.maa.backend.repository.entity.toMaaUserInfo
import java.time.LocalDateTime
import java.time.ZoneId

internal fun relationType(following: Boolean, followedBy: Boolean, self: Boolean = false): RelationType = when {
    self -> RelationType.SELF
    following && followedBy -> RelationType.MUTUAL
    following -> RelationType.FOLLOWING
    followedBy -> RelationType.FOLLOWED_BY
    else -> RelationType.NONE
}

class UserFollowService(
    private val userRepository: UserRepository,
) {
    fun follow(userId: Long, followUserId: Long) {
        if (userId == followUserId) throw MaaResultException(MaaStatusCode.SELF_FOLLOW)
        requireActiveUser(followUserId)
        userRepository.follow(userId, followUserId)
    }

    private fun requireActiveUser(id: Long) {
        val user = userRepository.findById(id)
        if (user == null || user.status <= 0) throw MaaResultException(MaaStatusCode.FOLLOW_TARGET_NOT_FOUND)
    }

    fun unfollow(userId: Long, followUserId: Long) {
        userRepository.unfollow(userId, followUserId)
    }

    fun getFollowingList(userId: Long, request: PageRequest): Page<MaaUserInfo> =
        userRepository.followPage(userId, request, fans = false).mapItems(::toListInfo)

    fun getFansList(userId: Long, request: PageRequest): Page<MaaUserInfo> =
        userRepository.followPage(userId, request, fans = true).mapItems(::toListInfo)

    // 列表沿用 activated = false，只有用户资料按 status 设置。
    private fun toListInfo(row: UserWithRelation) = row.user.toMaaUserInfo().copy(
        relation = relationType(row.following, row.followedBy),
        specialFollow = row.specialFollow,
        followedAt = row.followedAt.toInstantOrNull(),
    )

    fun setSpecialFollow(userId: Long, followUserId: Long, status: Boolean) {
        if (!status && userRepository.findFollow(userId, followUserId) == null) {
            return
        }
        if (userId == followUserId) throw MaaResultException(MaaStatusCode.SELF_FOLLOW, "不能特关自己哦～")
        if (status) requireActiveUser(followUserId)
        val updated = userRepository.setSpecialFollow(userId, followUserId, status)
        if (!updated && status) throw MaaResultException(MaaStatusCode.FOLLOW_REQUIRED)
    }

    fun getStatus(userId: Long, followUserId: Long): FollowStatusInfo {
        val follow = userRepository.findFollow(userId, followUserId)
        val theyFollowMe = userRepository.isFollowing(followUserId, userId)
        return FollowStatusInfo(
            following = follow != null,
            specialFollow = follow?.specialFollow ?: false,
            relation = relationType(follow != null, theyFollowMe, self = userId == followUserId),
            followedAt = follow?.updatedAt.toInstantOrNull(),
        )
    }

    private fun LocalDateTime?.toInstantOrNull() = this?.atZone(ZoneId.systemDefault())?.toInstant()
}
