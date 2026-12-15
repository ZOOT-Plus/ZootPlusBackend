package plus.maa.backend.service.level

import com.github.benmanes.caffeine.cache.Caffeine
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import plus.maa.backend.controller.response.copilot.ArkLevelInfoV2
import plus.maa.backend.controller.response.copilot.LevelPayload
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.repository.ktorm.ArkLevelRepository
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.time.LocalDateTime

internal const val LITE_WINDOW_MONTHS = 3

/**
 * 版本号必须由返回的同一批数据计算，否则客户端可能长期缓存错误内容。
 * 仅按 lite 区分快照；withSize 在缓存外投影，避免不同尺寸的缓存独立过期、版本不一致。
 */
@Service
class ArkLevelV2Service(private val arkLevelRepo: ArkLevelRepository) {
    @Volatile
    private var snapshots = newSnapshotCache()

    private fun newSnapshotCache() = Caffeine.newBuilder().expireAfterWrite(Duration.ofHours(1)).build<Boolean, LevelSnapshot>()

    fun snapshot(lite: Boolean): LevelSnapshot = snapshots.get(lite) {
        val rows = if (lite) {
            arkLevelRepo.findAllUpdatedSince(liteWindowStart())
        } else {
            arkLevelRepo.findAllOrdered()
        }
        LevelSnapshot(version = digest(rows), rows = rows)
    }

    @EventListener
    fun onArkLevelsChanged(event: ArkLevelsSyncedEvent) {
        // 切换缓存实例，仍在计算的旧快照只能写回旧实例。
        snapshots = newSnapshotCache()
        snapshot(lite = false)
        snapshot(lite = true)
    }

    companion object {
        fun liteWindowStart(): LocalDateTime = LocalDateTime.now().minusMonths(LITE_WINDOW_MONTHS.toLong())

        /** PostgreSQL 文本列不允许 NUL，可用作无歧义的字段分隔符。 */
        private const val FIELD_SEPARATOR = "\u0000"

        private fun digest(rows: List<ArkLevelEntity>): String {
            val md5 = MessageDigest.getInstance("MD5")
            rows.forEach { row ->
                md5.update(encode(row).toByteArray(StandardCharsets.UTF_8))
            }
            return md5.digest().joinToString("") { "%02x".format(it) }
        }

        /** 与 ArkLevelInfoV2 的字段及空值处理保持一致。两个尺寸选项共用版本号，因此宽高始终参与摘要。 */
        private fun encode(row: ArkLevelEntity): String = buildString {
            fun field(value: Any?) {
                append(value ?: "")
                append(FIELD_SEPARATOR)
            }
            field(row.levelId)
            field(row.stageId)
            field(row.catOne)
            field(row.catTwo)
            field(row.catThree)
            field(row.name)
            field(row.width)
            field(row.height)
        }
    }
}

data class LevelSnapshot(val version: String, val rows: List<ArkLevelEntity>) {
    fun toPayload(withSize: Boolean): LevelPayload = LevelPayload(
        version = version,
        levels = rows.map { it.toDto(withSize) },
    )

    private fun ArkLevelEntity.toDto(withSize: Boolean): ArkLevelInfoV2 = ArkLevelInfoV2(
        levelId = levelId ?: "",
        stageId = stageId ?: "",
        catOne = catOne ?: "",
        catTwo = catTwo ?: "",
        catThree = catThree ?: "",
        name = name ?: "",
        width = if (withSize) width else null,
        height = if (withSize) height else null,
    )
}
