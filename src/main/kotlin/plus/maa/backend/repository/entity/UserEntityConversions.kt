package plus.maa.backend.repository.entity

import plus.maa.backend.controller.response.user.MaaUserInfo

fun UserEntity.toMaaUserInfo(): MaaUserInfo {
    return MaaUserInfo(
        id = this.userId.toString(),
        userName = this.userName,
        followingCount = this.followingCount,
        fansCount = this.fansCount,
    )
}
