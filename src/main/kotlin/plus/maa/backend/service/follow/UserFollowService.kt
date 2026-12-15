package plus.maa.backend.service.follow

import org.springframework.stereotype.Service
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.Page
import plus.maa.backend.common.PageRequest
import plus.maa.backend.controller.response.user.FollowStatusInfo
import plus.maa.backend.controller.response.user.MaaUserInfo
import plus.maa.backend.controller.response.user.RelationType
import plus.maa.backend.repository.entity.toMaaUserInfo
import plus.maa.backend.repository.ktorm.UserRepository
import java.time.LocalDateTime
import java.time.ZoneId

@Service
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

    fun getFollowingList(userId: Long, request: PageRequest): Page<MaaUserInfo> {
        val users = userRepository.follows(userId, request)
        val targetIds = users.map { it.userId }
        val updatedAtMap = userRepository.getFollowUpdatedAtMap(userId, targetIds)
        val specialFollowIds = userRepository.getSpecialFollowedTargetIds(userId, targetIds)
        val mutualIds = userRepository.getFollowerTargetIds(targetIds, userId)
        return users.mapItems { user ->
            val info = user.toMaaUserInfo()
            val relation = if (user.userId in mutualIds) RelationType.MUTUAL else RelationType.FOLLOWING
            val followedAt = updatedAtMap[user.userId]?.atZone(ZoneId.systemDefault())?.toInstant()
            info.copy(
                relation = relation,
                specialFollow = user.userId in specialFollowIds,
                followedAt = followedAt,
            )
        }
    }

    fun getFansList(userId: Long, request: PageRequest): Page<MaaUserInfo> {
        val users = userRepository.fans(userId, request)
        val fanIds = users.map { it.userId }
        val fanUpdatedAtMap = userRepository.getFansUpdatedAtMap(fanIds, userId)
        val specialFollowIds = userRepository.getSpecialFollowedTargetIds(userId, fanIds)
        val iFollowBackIds = userRepository.getFollowedTargetIds(userId, fanIds)
        return users.mapItems { user ->
            val info = user.toMaaUserInfo()
            val relation = if (user.userId in iFollowBackIds) RelationType.MUTUAL else RelationType.FOLLOWED_BY
            val followedAt = fanUpdatedAtMap[user.userId]?.atZone(ZoneId.systemDefault())?.toInstant()
            info.copy(
                relation = relation,
                specialFollow = user.userId in specialFollowIds,
                followedAt = followedAt,
            )
        }
    }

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
        val relation = when {
            userId == followUserId -> RelationType.SELF
            follow != null && theyFollowMe -> RelationType.MUTUAL
            follow != null -> RelationType.FOLLOWING
            theyFollowMe -> RelationType.FOLLOWED_BY
            else -> RelationType.NONE
        }
        return FollowStatusInfo(
            following = follow != null,
            specialFollow = follow?.specialFollow ?: false,
            relation = relation,
            followedAt = follow?.updatedAt.toInstantOrNull(),
        )
    }

    private fun LocalDateTime?.toInstantOrNull() = this?.atZone(ZoneId.systemDefault())?.toInstant()
}
