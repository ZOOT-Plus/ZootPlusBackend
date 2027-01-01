package plus.maa.backend.service.level

import com.github.benmanes.caffeine.cache.Caffeine
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import plus.maa.backend.common.extensions.traceRun
import plus.maa.backend.common.utils.converter.ArkLevelEntityConverter
import plus.maa.backend.common.utils.converter.toArkLevelInfo
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.controller.response.copilot.ArkLevelInfo
import plus.maa.backend.repository.ArkLevelRepository
import plus.maa.backend.repository.GithubRepository
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.entity.ArkLevel
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.repository.entity.gamedata.ArkTilePos
import plus.maa.backend.repository.entity.gamedata.MaaArkStage
import plus.maa.backend.repository.entity.github.GithubCommit
import plus.maa.backend.repository.entity.github.GithubTree
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Optional
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.hours

class ArkLevelService(
    properties: MaaCopilotProperties,
    private val githubRepo: GithubRepository,
    private val redisCache: RedisCache,
    private val arkLevelRepo: ArkLevelRepository,
    private val arkLevelEntityConverter: ArkLevelEntityConverter,
    private val blockingIo: CoroutineDispatcher,
    private val onLevelsSynced: () -> Unit,
) {
    private val log = KotlinLogging.logger { }
    private val github = properties.github

    @Volatile
    private var dataHolder: ArkGameDataHolder? = null

    @Volatile
    private var dataHolderLoadedAt: Long = 0

    /** 多个任务共享快照，只有刷新时才互斥，避免重复下载。 */
    private val dataHolderMutex = Mutex()

    /** 默认复用一天内的快照。刷新失败时返回旧快照，从未成功抓取则返回 null。 */
    private suspend fun dataHolder(refresh: Boolean = false): ArkGameDataHolder? {
        if (!refresh && System.nanoTime() - dataHolderLoadedAt < Duration.ofDays(1).toNanos()) dataHolder?.let { return it }
        return dataHolderMutex.withLock {
            val cached = dataHolder
            if (cached != null && !refresh && System.nanoTime() - dataHolderLoadedAt < Duration.ofDays(1).toNanos()) return@withLock cached
            try {
                ArkGameDataHolder.fetch(githubRepo).also {
                    dataHolder = it
                    dataHolderLoadedAt = System.nanoTime()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error(e) { "获取游戏数据快照失败" }
                cached
            }
        }
    }

    suspend fun gameData(): ArkGameDataHolder = dataHolder() ?: error("游戏数据快照不可用")

    private fun levelCache() = Caffeine.newBuilder().maximumSize(500).expireAfterWrite(Duration.ofMinutes(5))

    private val levelInfos = levelCache().build<Unit, List<ArkLevelInfo>>()
    private val fuzzyLevels = levelCache().build<String, Optional<ArkLevel>>()

    val arkLevelInfos: List<ArkLevelInfo>
        get() = levelInfos.get(Unit) {
            arkLevelRepo.findAll().map(ArkLevelEntity::toArkLevelInfo)
        }

    fun findByLevelIdFuzzy(levelId: String): ArkLevel? = fuzzyLevels.get(levelId) {
        val matches = arkLevelRepo.findByLevelIdFuzzy(levelId)
        // 完整关卡 ID 也可能命中其他关卡的前缀（如 TR-1 和 TR-10）。
        val match = matches.firstOrNull { it.levelId == levelId } ?: matches.firstOrNull()
        Optional.ofNullable(match?.let(arkLevelEntityConverter::convertFromEntity))
    }.orElse(null)

    fun queryLevelInfosByKeyword(keyword: String): List<ArkLevelInfo> {
        val entities = arkLevelRepo.queryLevelByKeyword(keyword)
        return entities.map(ArkLevelEntity::toArkLevelInfo)
    }

    suspend fun syncLevelData() = log.traceRun("LEVEL") {
        try {
            logI { "开始同步地图数据" }
            val commit = githubRepo.getCommits(github.token).firstOrNull()
            checkNotNull(commit) { "获取地图数据最新 commit 失败" }

            // 同步范围改变时即使上游提交未变，也需要重新扫描此前跳过的文件。
            val stale = workIfStale("level:commit", "$LEVEL_SYNC_VERSION:${commit.sha}") {
                val trees = fetchTilePosGithubTreesToUpdate(commit)
                logI { "已发现 ${trees.size} 份地图数据" }

                val shaSet = withContext(blockingIo) { arkLevelRepo.findAllShaBy() }.map { it.sha }.toSet()
                val filtered = trees.filter { !shaSet.contains(it.sha) }

                if (filtered.isEmpty()) {
                    logI { "无新增地图数据" }
                    true
                } else {
                    // 新地图可能属于刚上线的活动，即使快照未过期也要刷新。
                    val holder = dataHolder(refresh = true) ?: error("游戏数据快照不可用，无法解析地图数据")
                    val complete = downloadAndSaveLevelDatum(filtered, ArkLevelParserDelegate(holder))

                    repairMissingActivityNames(LevelNameRepairSource.SYNC)
                    complete
                }
            }
            if (!stale) logI { "地图数据已是最新" }
            // 部分失败时也要让已落库的地图可见。
            if (stale) notifyLevelsSynced()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logE(e) { "同步地图数据失败" }
        }
    }

    // 仅更新开放状态不影响 V2 内容或 lite 范围，无需通知。
    private suspend fun notifyLevelsSynced() = withContext(blockingIo) { onLevelsSynced() }

    private suspend fun fetchTilePosGithubTreesToUpdate(commit: GithubCommit): List<GithubTree> {
        val segments = github.tilePosPath.split("/").filter(String::isNotEmpty)
        var folder = githubRepo.getTrees(github.token, commit.sha)
        for (s in segments) {
            val targetTree = folder.tree.firstOrNull { it.path == s && it.type == "tree" }
                ?: throw Exception("地图数据获取失败, 未找到文件夹 ${github.tilePosPath}")
            folder = githubRepo.getTrees(github.token, targetTree.sha)
        }
        return folder.tree.filter {
            it.type == "blob" &&
                it.path.endsWith(".json") &&
                it.path != "overview.json" &&
                !it.path.contains("roguelike") &&
                !it.path.startsWith("guide_")
        }
    }

    private suspend fun downloadAndSaveLevelDatum(trees: List<GithubTree>, parser: ArkLevelParserDelegate) = log.traceRun("LEVEL") {
        val total = trees.size
        logI { " $total 份地图数据需要更新" }

        val success = AtomicInteger(0)
        val fail = AtomicInteger(0)
        val pass = AtomicInteger(0)
        fun current() = success.get() + fail.get() + pass.get()

        val startTime = System.currentTimeMillis()
        fun duration() = (System.currentTimeMillis() - startTime) / 1000
        fun entryInfo(path: String, result: String) = "[${current()}/$total][${duration()}s] 更新 $path $result"

        val semaphore = Semaphore(20)
        suspend fun downloadAndSave(tree: GithubTree) = try {
            val fileName = GithubRepository.encode(tree.path)
            val url = "https://raw.githubusercontent.com/${github.repoAndBranch}/${github.tilePosPath}/$fileName"
            val tilePos = githubRepo.getRawJson<ArkTilePos>(url, MAX_LEVEL_BYTES)
            val level = parser.parseLevel(tilePos, tree.sha)
            checkNotNull(level) {
                "地图数据解析失败, code: ${tilePos.code}, levelId: ${tilePos.levelId}," +
                    " name: ${tilePos.name}, stageId: ${tilePos.stageId}"
            }
            if (level === ArkLevel.EMPTY) {
                pass.incrementAndGet()
                logI { entryInfo(tree.path, "未知类型，跳过") }
            } else {
                val entity = arkLevelEntityConverter.convertToEntityWithAutoId(level)
                withContext(blockingIo) { arkLevelRepo.save(entity) }
                success.incrementAndGet()
                logI { entryInfo(tree.path, "成功") }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail.incrementAndGet()
            logE(e) { entryInfo(tree.path, "失败") }
        }

        coroutineScope { trees.map { async { semaphore.withPermit { downloadAndSave(it) } } }.awaitAll() }
        logI { "地图数据更新完成, 成功:${success.get()}, 失败:${fail.get()}, 跳过:${pass.get()}, 总用时 ${duration()}s" }
        fail.get() == 0
    }

    suspend fun updateActivitiesOpenStatus() = log.traceRun("ACTIVITIES-OPEN-STATUS") {
        try {
            logI { "准备更新" }
            val content = githubRepo.getContents(github.token, "resource").firstOrNull { it.isFile && "stages.json" == it.name }
            val downloadUrl = checkNotNull(content?.downloadUrl) { "数据不存在" }

            // 地图与开放状态独立同步，stages.json 未变时也可能有新入库的活动关卡。
            val stale = workIfStale("level:stages:sha", content.sha, hasPendingRows = {
                withContext(blockingIo) { arkLevelRepo.hasUnknownOpenStatus(ArkLevelType.ACTIVITIES.display) }
            }) {
                logI { "开始下载数据" }
                val openStages = githubRepo.getRawJson<List<MaaArkStage>>(downloadUrl, MAX_LEVEL_BYTES)
                val openStageKeys = openStages.map { ArkLevelUtil.getKeyInfoById(it.stageId) }.toSet()
                val now = LocalDateTime.now()

                logI { "下载完成，开始更新" }
                updateLevelsOfTypeInBatch(ArkLevelType.ACTIVITIES) { entity ->
                    entity.isOpen = ArkLevelUtil.getKeyInfoById(entity.stageId) in openStageKeys
                    entity.closeTime = if (entity.isOpen ?: false) null else entity.closeTime ?: now
                }
                logI { "更新完成" }
                true
            }
            if (!stale) logI { "已是最新" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error(e) { "[ACTIVITIES-OPEN-STATUS] 更新失败" }
        }
    }

    suspend fun updateCrisisV2OpenStatus() = log.traceRun("CRISIS-V2-OPEN-STATUS") {
        logI { "准备更新开放状态" }
        val holder = dataHolder() ?: error("游戏数据快照不可用，无法更新危机合约开放状态")
        ArkGameDataHolder.updateCrisisV2Info(holder, githubRepo)
        val nowTime = LocalDateTime.now()

        updateLevelsOfTypeInBatch(ArkLevelType.RUNE) { entity ->
            val info = holder.findCrisisV2InfoById(entity.stageId) ?: return@updateLevelsOfTypeInBatch
            entity.closeTime = LocalDateTime.ofEpochSecond(info.endTs, 0, ZoneOffset.UTC)
            entity.isOpen = entity.closeTime?.isAfter(nowTime)
        }
        logI { "开放状态更新完毕" }
    }

    /** 先查是否有空名，避免无事可做时仍下载游戏数据。 */
    suspend fun repairMissingActivityNames(source: LevelNameRepairSource): LevelNameRepairStat = log.traceRun("LEVEL-NAME-REPAIR") {
        try {
            if (source == LevelNameRepairSource.STARTUP && !acquireStartupRepairSlot()) {
                logI { "近期已执行过活动名回填，跳过本次启动触发" }
                return@traceRun LevelNameRepairStat(0, 0, 0, 0)
            }
            val blank = withContext(blockingIo) {
                arkLevelRepo.countBlankCatTwoByCatOne(ArkLevelType.ACTIVITIES.display)
            }
            if (blank == 0L) {
                logI { "无缺失活动名，无需回填" }
                return@traceRun LevelNameRepairStat(0, 0, 0, 0)
            }
            // 活动名可能晚于地图发布，每日回填时强制刷新。
            val holder = dataHolder(refresh = source == LevelNameRepairSource.DAILY)
            if (holder == null) {
                logI { "游戏数据快照不可用（$blank 行待回填），留待下次执行" }
                return@traceRun LevelNameRepairStat(blank.toInt(), 0, 0, blank.toInt())
            }
            val stat = repairMissingActivityNames(holder)
            stat
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logE(e) { "回填缺失活动名失败" }
            LevelNameRepairStat(0, 0, 0, 0)
        }
    }

    private suspend fun acquireStartupRepairSlot(): Boolean = try {
        withContext(blockingIo) { redisCache.setCacheIfAbsent(REPAIR_LAST_RUN_KEY, REPAIR_LAST_RUN_FLAG, 24.hours) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn(e) { "活动名回填的节流检查失败，本轮照常执行" }
        true
    }

    internal suspend fun repairMissingActivityNames(holder: ArkGameDataHolder): LevelNameRepairStat = log.traceRun("LEVEL-NAME-REPAIR") {
        val blanks = withContext(blockingIo) {
            arkLevelRepo.findAllBlankCatTwoByCatOne(ArkLevelType.ACTIVITIES.display)
        }
        if (blanks.isEmpty()) return@traceRun LevelNameRepairStat(0, 0, 0, 0)

        val parser = ArkLevelParserDelegate(holder)
        val resolved = blanks.mapNotNull { entity ->
            resolveActivityName(parser, entity)
                ?.takeIf { it.isNotBlank() }
                ?.let { entity.id to it }
        }
        val stillEmpty = blanks.size - resolved.size

        val repaired = withContext(blockingIo) { arkLevelRepo.updateCatTwoByIds(resolved) }
        val skipped = resolved.size - repaired

        logI { "活动名回填完成：扫描 ${blanks.size}，修复 $repaired，竞争跳过 $skipped，仍缺失 $stillEmpty" }
        LevelNameRepairStat(blanks.size, repaired, skipped, stillEmpty)
    }.also { stat ->
        // 活动名参与快照摘要，只有实际写入后才需要刷新。
        if (stat.repaired > 0) notifyLevelsSynced()
    }

    /** 仅活动关卡的 cat_three 保留原始地图编号，可用库中字段重建解析输入而不下载地图。 */
    private fun resolveActivityName(parser: ArkLevelParserDelegate, entity: ArkLevelEntity): String? {
        val tilePos = ArkTilePos(
            code = entity.catThree,
            levelId = entity.levelId,
            name = entity.name,
            stageId = entity.stageId,
            width = entity.width,
            height = entity.height,
        )
        return try {
            parser.parseLevel(tilePos, entity.sha)?.catTwo
        } catch (e: Exception) {
            log.error(e) { "重建地图数据失败: id=${entity.id}, levelId=${entity.levelId}" }
            null
        }
    }

    /**
     * 回填时间仅用于判断是否进入 lite 窗口，不代表真实同步时间。
     * 按窗口起点的文件名而非 SHA 判断：同一地图可能有多个历史版本，按 SHA 会把旧版本误判为新增。
     * 已从上游移除的文件可能被误判为新增，同名重建的文件可能被判为旧关卡。
     */
    suspend fun backfillUpdatedAt(source: UpdatedAtBackfillSource): UpdatedAtBackfillStat = log.traceRun("LEVEL-UPDATED-AT-BACKFILL") {
        val pending = try {
            withContext(blockingIo) { arkLevelRepo.countNullUpdatedAt() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logE(e) { "查询待回填的 updated_at 行数失败" }
            return@traceRun UpdatedAtBackfillStat()
        }
        if (pending == 0L) {
            logI { "无待回填的 updated_at 行，跳过（$source）" }
            return@traceRun UpdatedAtBackfillStat()
        }
        logI { "开始回填 updated_at（$source），待处理 $pending 行" }

        try {
            val windowStart = ArkLevelV2Service.liteWindowStart()
            val until = windowStart.toInstant(ZoneOffset.UTC).toString()
            val boundaryCommit = githubRepo.getCommitsOfPath(github.token, github.tilePosPath, until).firstOrNull()
            if (boundaryCommit == null) {
                logI { "未取到 $windowStart 之前的提交，$pending 行留待下次执行" }
                return@traceRun UpdatedAtBackfillStat(scanned = pending.toInt())
            }
            val oldPaths = fetchTilePosGithubTreesToUpdate(boundaryCommit).mapTo(HashSet()) { it.path }

            val blanks = withContext(blockingIo) { arkLevelRepo.findAllNullUpdatedAt() }
            val (inWindow, outOfWindow) = blanks.partition { row ->
                // 缺少标识时无法判断，按窗口外处理。
                val fileName = row.upstreamFileName()
                fileName != null && fileName !in oldPaths
            }
            val now = LocalDateTime.now()
            val updates = inWindow.map { it.id to now } +
                outOfWindow.map { it.id to windowStart.minusDays(1) }
            val written = withContext(blockingIo) { arkLevelRepo.updateUpdatedAtByIds(updates) }

            logI { "updated_at 回填完成：扫描 ${blanks.size}，窗口内 ${inWindow.size}，窗口外 ${outOfWindow.size}，实际写入 $written" }
            UpdatedAtBackfillStat(blanks.size, inWindow.size, outOfWindow.size, written)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logE(e) { "updated_at 回填失败，$pending 行留待下次执行" }
            UpdatedAtBackfillStat(scanned = pending.toInt())
        }
    }.also { stat ->
        if (stat.written > 0) notifyLevelsSynced()
    }

    private fun ArkLevelEntity.upstreamFileName(): String? {
        val stageId = stageId ?: return null
        val levelId = levelId ?: return null
        return "$stageId-${levelId.replace('/', '-')}.json"
    }

    suspend fun updateLevelsOfTypeInBatch(catOne: ArkLevelType, batchSize: Int = 1000, block: (ArkLevelRepository.OpenStatusRow) -> Unit) {
        require(batchSize > 0) { "Page size must not be less than one" }
        var afterId: Long? = null
        while (true) {
            val page = withContext(blockingIo) { arkLevelRepo.findOpenStatusPage(catOne.display, afterId, batchSize) }
            val changes = page.filter { row ->
                val wasOpen = row.isOpen
                val previousCloseTime = row.closeTime
                block(row)
                row.isOpen != wasOpen || row.closeTime != previousCloseTime
            }
            if (changes.isNotEmpty()) withContext(blockingIo) { arkLevelRepo.updateOpenStatus(changes) }
            if (page.size < batchSize) return
            afterId = page.last().id
        }
    }

    /** 返回是否执行过同步；只有整批完成才推进 SHA，失败项下次重试。 */
    private suspend fun workIfStale(
        key: String,
        requiredValue: String,
        hasPendingRows: suspend () -> Boolean = { false },
        block: suspend () -> Boolean,
    ): Boolean {
        val current = withContext(blockingIo) { redisCache.getCache<String>(key) }
        if (current == requiredValue && !hasPendingRows()) return false
        if (block()) withContext(blockingIo) { redisCache.setData(key, requiredValue) }
        return true
    }

    companion object {
        private const val LEVEL_SYNC_VERSION = 2

        private const val MAX_LEVEL_BYTES = 2L * 1024 * 1024

        private const val REPAIR_LAST_RUN_KEY = "level:name-repair:last-run"

        private const val REPAIR_LAST_RUN_FLAG = "1"
    }
}
