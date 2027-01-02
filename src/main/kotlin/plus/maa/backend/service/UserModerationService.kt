package plus.maa.backend.service

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.Serializable
import plus.maa.backend.cache.LocalCaches
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.UserModerationRepository

@Serializable
data class UserBanResult(val banId: Long, val copilots: Int, val sets: Int)

class UserModerationService(
    private val repository: UserModerationRepository,
    private val caches: LocalCaches,
    private val redis: RedisCache,
) {
    private val log = KotlinLogging.logger { }

    fun ban(actor: Long, target: Long, reason: String): UserBanResult {
        val normalized = reason.trim()
        if (normalized.isEmpty() || normalized.length > 500) throw MaaResultException(MaaStatusCode.INVALID_BAN_REASON)
        val result = repository.ban(actor, target, normalized)
        invalidate()
        return UserBanResult(result.banId, result.copilots, result.sets)
    }

    fun unban(actor: Long, target: Long): UserBanResult {
        val result = repository.unban(actor, target)
        invalidate()
        return UserBanResult(result.banId, result.copilots, result.sets)
    }

    private fun invalidate() {
        caches.copilots.invalidateAll()
        try {
            redis.removeCacheByPattern("home:*")
        } catch (e: Exception) {
            log.warn(e) { "用户封禁状态已提交，但首页缓存清理失败" }
        }
    }
}
