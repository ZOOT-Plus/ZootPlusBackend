package plus.maa.backend.repository.ktorm

import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.postgresql.util.PSQLException
import org.springframework.data.domain.PageRequest
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.support.TransactionTemplate
import plus.maa.backend.cache.InternalComposeCache
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.MaaUser
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.service.EmailService
import plus.maa.backend.service.UserDetailServiceImpl
import plus.maa.backend.service.UserService
import plus.maa.backend.service.jwt.JwtService
import java.time.Instant
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

class UserRepositoryTest : TestDbSupport() {
    private val repository = UserRepository(jdbi)

    private val userService: UserService by lazy {
        UserService(
            userRepository = repository,
            emailService = mockk<EmailService>(relaxed = true),
            passwordEncoder = mockk<PasswordEncoder>(relaxed = true),
            userDetailService = UserDetailServiceImpl(repository),
            jwtService = JwtService(MaaCopilotProperties()),
        )
    }

    private fun addUser(
        userName: String,
        email: String,
        status: Int = 1,
        pwdUpdateTime: Instant = Instant.parse("2024-01-01T00:00:00Z"),
        followingCount: Int = 0,
        fansCount: Int = 0,
    ): UserEntity {
        val user = UserEntity(
            userName = userName,
            email = email,
            password = "password-of-$userName",
            status = status,
            pwdUpdateTime = pwdUpdateTime,
            followingCount = followingCount,
            fansCount = fansCount,
        )
        repository.insertEntity(user)
        return user
    }

    private fun addFollow(
        userId: Long,
        followUserId: Long,
        specialFollow: Boolean = false,
        updatedAt: LocalDateTime = LocalDateTime.of(2025, 1, 1, 0, 0, 0),
    ) {
        jdbi.useHandle<Exception> { handle ->
            handle.createUpdate(
                """
                INSERT INTO user_follow (user_id, follow_user_id, special_follow, updated_at)
                VALUES (:userId, :followUserId, :specialFollow, :updatedAt)
                """.trimIndent(),
            )
                .bind("userId", userId)
                .bind("followUserId", followUserId)
                .bind("specialFollow", specialFollow)
                .bind("updatedAt", updatedAt)
                .execute()
        }
    }

    private fun countFollow(userId: Long, followUserId: Long): Int = jdbi.withHandle<Int, Exception> { handle ->
        handle.createQuery(
            "SELECT COUNT(*) FROM user_follow WHERE user_id = :userId AND follow_user_id = :followUserId",
        )
            .bind("userId", userId)
            .bind("followUserId", followUserId)
            .mapTo(Long::class.java)
            .one()
            .toInt()
    }

    private fun totalFollowRows(): Int = jdbi.withHandle<Int, Exception> { handle ->
        handle.createQuery("SELECT COUNT(*) FROM user_follow")
            .mapTo(Long::class.java)
            .one()
            .toInt()
    }

    private fun executeSql(sql: String) {
        dataSource.connection.use { conn ->
            conn.createStatement().use { it.execute(sql) }
        }
    }

    private fun findPsqlException(t: Throwable): PSQLException? =
        generateSequence(t) { it.cause }.filterIsInstance<PSQLException>().firstOrNull()

    private fun assertUniqueConstraintViolation(block: () -> Unit) {
        val ex = assertThrows(Exception::class.java) { block() }
        val psql = findPsqlException(ex)
        assertNotNull(psql, "异常链中应包含 PSQLException，实际=${ex::class.simpleName}: ${ex.message}")
        assertEquals("23505", psql!!.sqlState)
    }

    @Test
    fun findByEmail_hitAndMiss() {
        addUser("alice", "alice@example.com")

        val found = repository.findByEmail("alice@example.com")
        assertNotNull(found)
        assertEquals("alice", found!!.userName)
        assertNull(repository.findByEmail("nobody@example.com"))
        assertNull(repository.findByEmail("Alice@example.com"))
    }

    @Test
    fun existsByUserName_trueFalseAndDuplicatesAllowed() {
        addUser("dup", "dup-1@example.com")
        addUser("dup", "dup-2@example.com")

        assertTrue(repository.existsByUserName("dup"))
        assertFalse(repository.existsByUserName("nope"))
        assertEquals(2, repository.count())
    }

    @Test
    fun findAllById_partialHitAndEmptyGuard() {
        val a = addUser("a", "a@example.com")
        val b = addUser("b", "b@example.com")
        addUser("c", "c@example.com")

        val hit = repository.findAllById(listOf(a.userId, b.userId, 999L))
        assertEquals(setOf(a.userId, b.userId), hit.map { it.userId }.toSet())

        assertTrue(repository.findAllById(emptyList<Long>()).isEmpty())

        assertTrue(repository.findAllById(listOf(888L, 999L)).isEmpty())
    }

    @Test
    fun findById_hitMissAndZero() {
        val a = addUser("find-me", "find-me@example.com")

        assertEquals(a.userId, repository.findById(a.userId)!!.userId)
        assertNull(repository.findById(999L))
        assertNull(repository.findById(0L))
    }

    @Test
    fun deleteById_affectedRowsSemantics() {
        val a = addUser("delete-me", "delete-me@example.com")

        assertTrue(repository.deleteById(a.userId))
        assertNull(repository.findById(a.userId))
        assertFalse(repository.deleteById(a.userId))
        assertFalse(repository.deleteById(0L))
        assertFalse(repository.deleteById(999L))
    }

    @Test
    fun existsById_trueFalse() {
        val a = addUser("exists-me", "exists-me@example.com")

        assertTrue(repository.existsById(a.userId))
        assertFalse(repository.existsById(999L))
        assertFalse(repository.existsById(0L))
    }

    @Test
    fun findAllAndCount_emptyAndPopulated() {
        assertEquals(0, repository.count())
        assertTrue(repository.findAll().isEmpty())

        addUser("f1", "f1@example.com")
        addUser("f2", "f2@example.com")

        assertEquals(2, repository.count())
        assertEquals(2, repository.findAll().size)
    }

    @Test
    fun createFromMaaUser_copiesFieldsAndKeepsUserIdZero() {
        val maaUser = MaaUser(
            userId = "42",
            userName = "maa-name",
            email = "maa@example.com",
            password = "maa-pwd",
            status = 1,
            pwdUpdateTime = Instant.parse("2024-04-04T04:04:04.456Z"),
            followingCount = 6,
            fansCount = 8,
        )

        val entity = repository.createFromMaaUser(maaUser)

        assertEquals(0L, entity.userId)
        assertEquals("maa-name", entity.userName)
        assertEquals("maa@example.com", entity.email)
        assertEquals("maa-pwd", entity.password)
        assertEquals(1, entity.status)
        assertEquals(Instant.parse("2024-04-04T04:04:04.456Z"), entity.pwdUpdateTime)
        assertEquals(6, entity.followingCount)
        assertEquals(8, entity.fansCount)
    }

    @Test
    fun insertEntity_backfillsIdAndRoundTripsAllColumns() {
        val entity = repository.insertEntity(
            UserEntity(
                userName = "insert-entity",
                email = "insert@example.com",
                password = "pwd",
                status = 1,
                pwdUpdateTime = Instant.parse("2024-02-02T02:02:02.123Z"),
                followingCount = 3,
                fansCount = 4,
            ),
        )

        assertTrue(entity.userId > 0, "bigserial 主键应回填")
        val loaded = repository.findById(entity.userId)!!
        assertEquals(entity.userId, loaded.userId)
        assertEquals("insert-entity", loaded.userName)
        assertEquals("insert@example.com", loaded.email)
        assertEquals("pwd", loaded.password)
        assertEquals(1, loaded.status)
        assertEquals(Instant.parse("2024-02-02T02:02:02.123Z"), loaded.pwdUpdateTime)
        assertEquals(3, loaded.followingCount)
        assertEquals(4, loaded.fansCount)
    }

    @Test
    fun insertEntity_consecutiveIdsIncrementFromOne() {
        repeat(3) {
            repository.insertEntity(
                UserEntity(
                    userName = "seq-$it",
                    email = "seq-$it@example.com",
                    password = "pwd",
                    status = 0,
                    pwdUpdateTime = Instant.parse("2024-01-01T00:00:00Z"),
                    followingCount = 0,
                    fansCount = 0,
                ),
            )
        }
        assertEquals(listOf(1L, 2L, 3L), repository.findAll().map { it.userId }.sorted())
    }

    @Test
    fun insertEntity_duplicateEmailThrowsUniqueConstraint() {
        addUser("first", "same@example.com")
        val second = UserEntity(
            userName = "second",
            email = "same@example.com",
            password = "pwd",
            status = 0,
            pwdUpdateTime = Instant.parse("2024-01-01T00:00:00Z"),
            followingCount = 0,
            fansCount = 0,
        )
        assertUniqueConstraintViolation { repository.insertEntity(second) }
        assertEquals(1, repository.count())
    }

    @Test
    fun insertEntity_pwdUpdateTimeTruncatedToTimestamp3Millis() {
        // pwd_update_time 为 timestamp(3)，读回时会舍入到毫秒。
        val subMillis = Instant.parse("2024-03-03T03:03:03.123456789Z")
        val entity = repository.insertEntity(
            UserEntity(
                userName = "precision",
                email = "precision@example.com",
                password = "pwd",
                status = 0,
                pwdUpdateTime = subMillis,
                followingCount = 0,
                fansCount = 0,
            ),
        )

        val loaded = repository.findById(entity.userId)!!
        val diffNanos = ChronoUnit.NANOS.between(subMillis, loaded.pwdUpdateTime)
        assertTrue(Math.abs(diffNanos) < 1_000_000L, "读回与写入应相差 <1ms，实际 diff=${diffNanos}ns")
    }

    @Test
    fun updateEntity_onlyChangedColumnsAreFlushed() {
        val user = addUser(
            userName = "flush",
            email = "flush@example.com",
            status = 1,
            followingCount = 5,
            fansCount = 7,
        )
        val loaded = repository.findById(user.userId)!!
        loaded.status = 2

        repository.updateEntity(loaded)

        val re = repository.findById(user.userId)!!
        assertEquals(2, re.status)
        assertEquals("flush", re.userName)
        assertEquals("flush@example.com", re.email)
        assertEquals("password-of-flush", re.password)
        assertEquals(5, re.followingCount)
        assertEquals(7, re.fansCount)
        assertEquals(user.pwdUpdateTime, re.pwdUpdateTime)
    }

    @Test
    fun updateEntity_allFieldsRoundTrip() {
        val user = addUser("upd-all", "upd-all@example.com")
        val loaded = repository.findById(user.userId)!!
        loaded.userName = "upd-all-new"
        loaded.password = "new-pwd"
        loaded.status = 2
        loaded.pwdUpdateTime = Instant.parse("2025-05-05T05:05:05.555Z")
        loaded.followingCount = 11
        loaded.fansCount = 22

        repository.updateEntity(loaded)

        val re = repository.findById(user.userId)!!
        assertEquals("upd-all-new", re.userName)
        assertEquals("upd-all@example.com", re.email)
        assertEquals("new-pwd", re.password)
        assertEquals(2, re.status)
        assertEquals(Instant.parse("2025-05-05T05:05:05.555Z"), re.pwdUpdateTime)
        assertEquals(11, re.followingCount)
        assertEquals(22, re.fansCount)
    }

    @Test
    fun save_newEntityInsertsAndBackfillsId() {
        val user = UserEntity(
            userName = "save-new",
            email = "save-new@example.com",
            password = "pwd",
            status = 1,
            pwdUpdateTime = Instant.parse("2024-01-01T00:00:00Z"),
            followingCount = 0,
            fansCount = 0,
        )

        repository.save(user)

        assertTrue(user.userId > 0, "新实体应插入并回填自增 id")
        assertEquals(1, repository.count())
        assertNotNull(repository.findById(user.userId))
    }

    @Test
    fun save_explicitNonExistentIdInsertsThatId() {
        val user = UserEntity(
            userId = 999L,
            userName = "save-explicit",
            email = "save-explicit@example.com",
            password = "pwd",
            status = 1,
            pwdUpdateTime = Instant.parse("2024-01-01T00:00:00Z"),
            followingCount = 0,
            fansCount = 0,
        )

        repository.save(user)

        assertEquals(999L, user.userId)
        assertNotNull(repository.findById(999L))
        assertEquals(1, repository.count())
    }

    @Test
    fun save_explicitZeroIdBackfillsId() {
        val user = UserEntity(
            userId = 0L,
            userName = "save-zero",
            email = "save-zero@example.com",
            password = "pwd",
            status = 1,
            pwdUpdateTime = Instant.parse("2024-01-01T00:00:00Z"),
            followingCount = 0,
            fansCount = 0,
        )

        repository.save(user)

        assertTrue(user.userId > 0, "userId==0 应自增回填而非按 0 插入")
        assertEquals(1, repository.count())
        assertNull(repository.findById(0L), "user_id=0 的行不再存在")
    }

    @Test
    fun save_existingEntityUpdatesWithoutNewRow() {
        val user = addUser("save-existing", "save-existing@example.com")
        val loaded = repository.findById(user.userId)!!
        loaded.fansCount = 42

        repository.save(loaded)

        assertEquals(1, repository.count(), "已存在实体应 UPDATE 而非新增行")
        assertEquals(42, repository.findById(user.userId)!!.fansCount)
    }

    @Test
    fun follow_insertsRowAndIncrementsBothCounters() {
        val a = addUser("follower", "follower@example.com")
        val b = addUser("followed", "followed@example.com")

        repository.follow(a.userId, b.userId)

        assertEquals(1, countFollow(a.userId, b.userId))
        assertEquals(1, repository.findById(a.userId)!!.followingCount)
        assertEquals(1, repository.findById(b.userId)!!.fansCount)
        val row = repository.findFollow(a.userId, b.userId)!!
        assertFalse(row.specialFollow, "新关注默认 special_follow=false")
        val now = LocalDateTime.now()
        assertTrue(row.updatedAt.isAfter(now.minusMinutes(1)), "updated_at 应≈当前时间")
        assertTrue(row.updatedAt.isBefore(now.plusMinutes(1)), "updated_at 应≈当前时间")
    }

    @Test
    fun follow_isIdempotent() {
        val a = addUser("idem", "idem@example.com")
        val b = addUser("idem-b", "idem-b@example.com")

        repository.follow(a.userId, b.userId)
        repository.follow(a.userId, b.userId)

        assertEquals(1, totalFollowRows(), "重复 follow 不应重复插行")
        assertEquals(1, countFollow(a.userId, b.userId))
        assertEquals(1, repository.findById(a.userId)!!.followingCount)
        assertEquals(1, repository.findById(b.userId)!!.fansCount)
    }

    @Test
    fun follow_selfFollowIsAllowedAndCountsBothSides() {
        val a = addUser("self", "self@example.com")

        repository.follow(a.userId, a.userId)

        assertEquals(1, countFollow(a.userId, a.userId))
        assertEquals(1, repository.findById(a.userId)!!.followingCount)
        assertEquals(1, repository.findById(a.userId)!!.fansCount)
    }

    @Test
    fun follow_nonExistentUserInsertsRowWithoutFkError() {
        // user_follow 没有外键约束，目标用户不存在也能插入。
        val a = addUser("lonely", "lonely@example.com")

        repository.follow(a.userId, 999L)

        assertEquals(1, countFollow(a.userId, 999L))
        assertEquals(1, repository.findById(a.userId)!!.followingCount)
        assertNull(repository.findById(999L))
    }

    @Test
    fun follow_rollsBackAllStatementsWhenLaterStatementFails() {
        val a = addUser("tx-a", "tx-a@example.com")
        val b = addUser("tx-b", "tx-b@example.com")

        executeSql(
            """
            CREATE OR REPLACE FUNCTION force_fail_on_user_update() RETURNS trigger AS $$
            BEGIN
                RAISE EXCEPTION 'forced failure for rollback test';
            END;
            $$ LANGUAGE plpgsql
            """.trimIndent(),
        )
        executeSql("DROP TRIGGER IF EXISTS trg_force_fail_user_update ON \"user\"")
        executeSql(
            "CREATE TRIGGER trg_force_fail_user_update BEFORE UPDATE ON \"user\" " +
                "FOR EACH ROW EXECUTE FUNCTION force_fail_on_user_update()",
        )
        try {
            val tx = TransactionTemplate(DataSourceTransactionManager(dataSource))
            val ex = assertThrows(Exception::class.java) {
                tx.execute<Unit> { repository.follow(a.userId, b.userId) }
            }
            val psql = findPsqlException(ex)
            if (psql != null) {
                assertEquals("P0001", psql.sqlState)
            }
            assertEquals(0, countFollow(a.userId, b.userId))
            assertEquals(0, repository.findById(a.userId)!!.followingCount)
            assertEquals(0, repository.findById(b.userId)!!.fansCount)
        } finally {
            executeSql("DROP TRIGGER IF EXISTS trg_force_fail_user_update ON \"user\"")
            executeSql("DROP FUNCTION IF EXISTS force_fail_on_user_update()")
        }
    }

    @Test
    fun unfollow_deletesRowAndDecrementsBothCounters() {
        val a = addUser("uf", "uf@example.com")
        val b = addUser("uf-b", "uf-b@example.com")
        repository.follow(a.userId, b.userId)

        repository.unfollow(a.userId, b.userId)

        assertEquals(0, countFollow(a.userId, b.userId))
        assertEquals(0, repository.findById(a.userId)!!.followingCount)
        assertEquals(0, repository.findById(b.userId)!!.fansCount)
    }

    @Test
    fun unfollow_isIdempotentWhenNotFollowing() {
        val a = addUser("uf-idem", "uf-idem@example.com")
        val b = addUser("uf-idem-b", "uf-idem-b@example.com")

        repository.unfollow(a.userId, b.userId)

        assertEquals(0, totalFollowRows())
        assertEquals(0, repository.findById(a.userId)!!.followingCount)
        assertEquals(0, repository.findById(b.userId)!!.fansCount)
    }

    @Test
    fun unfollow_thenFollowReestablishesRelationship() {
        val a = addUser("uf-re", "uf-re@example.com")
        val b = addUser("uf-re-b", "uf-re-b@example.com")

        repository.follow(a.userId, b.userId)
        repository.unfollow(a.userId, b.userId)
        repository.follow(a.userId, b.userId)

        assertEquals(1, countFollow(a.userId, b.userId))
        assertEquals(1, totalFollowRows())
        assertEquals(1, repository.findById(a.userId)!!.followingCount)
        assertEquals(1, repository.findById(b.userId)!!.fansCount)
    }

    @Test
    fun follows_returnsFollowedUsersIncludingSpecial() {
        val a = addUser("fa", "fa@example.com")
        val b = addUser("fb", "fb@example.com")
        val c = addUser("fc", "fc@example.com")
        repository.follow(a.userId, b.userId)
        repository.follow(a.userId, c.userId)
        repository.setSpecialFollow(a.userId, c.userId, true)

        val followed = repository.follows(a.userId, PageRequest.of(0, 10)).content

        assertEquals(setOf(b.userId, c.userId), followed.map { it.userId }.toSet(), "普通关注与特关都应返回")
        assertEquals(setOf("fb", "fc"), followed.map { it.userName }.toSet())
    }

    @Test
    fun follows_emptyWhenNoFollows() {
        val a = addUser("fa-empty", "fa-empty@example.com")

        assertTrue(repository.follows(a.userId, PageRequest.of(0, 10)).content.isEmpty())
        assertTrue(repository.follows(a.userId, PageRequest.of(0, 10)).totalElements == 0L)
        assertTrue(repository.follows(999L, PageRequest.of(0, 10)).content.isEmpty())
    }

    @Test
    fun follows_excludesDeletedFollowedUser() {
        val a = addUser("fa-del", "fa-del@example.com")
        val b = addUser("fb-del", "fb-del@example.com")
        val c = addUser("fc-del", "fc-del@example.com")
        repository.follow(a.userId, b.userId)
        repository.follow(a.userId, c.userId)
        repository.deleteById(b.userId)

        val followed = repository.follows(a.userId, PageRequest.of(0, 10)).content

        assertEquals(listOf(c.userId), followed.map { it.userId })
    }

    @Test
    fun fans_returnsFollowers() {
        val a = addUser("fan-a", "fan-a@example.com")
        val b = addUser("fan-b", "fan-b@example.com")
        val c = addUser("fan-c", "fan-c@example.com")
        repository.follow(a.userId, b.userId)
        repository.follow(c.userId, b.userId)

        val fans = repository.fans(b.userId, PageRequest.of(0, 10)).content

        assertEquals(setOf(a.userId, c.userId), fans.map { it.userId }.toSet())
        assertTrue(repository.fans(a.userId, PageRequest.of(0, 10)).content.isEmpty(), "无人关注 a")
        assertTrue(repository.fans(999L, PageRequest.of(0, 10)).content.isEmpty())
    }

    @Test
    fun follows_paginateMatchesUserFollowServiceUsage() {
        val a = addUser("fp", "fp@example.com")
        val b = addUser("fp-b", "fp-b@example.com")
        val c = addUser("fp-c", "fp-c@example.com")
        repository.follow(a.userId, b.userId)
        repository.follow(a.userId, c.userId)

        val page = repository.follows(a.userId, PageRequest.of(0, 1))

        assertEquals(2L, page.totalElements)
        assertEquals(1, page.content.size)
        assertTrue(
            page.content.single().userId in setOf(b.userId, c.userId),
            "页内元素应为 b 或 c 之一，实际=${page.content.map { it.userId }}",
        )
        assertEquals(1, repository.follows(a.userId, PageRequest.of(1, 1)).content.size)
        assertTrue(repository.follows(a.userId, PageRequest.of(5, 1)).content.isEmpty())
    }

    @Test
    fun getFollowUpdatedAtMap_hitsPartialAndEmptyGuard() {
        val t2 = LocalDateTime.of(2025, 5, 1, 10, 0, 0, 123_000_000)
        val t3 = LocalDateTime.of(2025, 5, 2, 11, 0, 0, 456_000_000)
        addFollow(1L, 2L, updatedAt = t2)
        addFollow(1L, 3L, updatedAt = t3)
        addFollow(1L, 4L)

        assertEquals(mapOf(2L to t2, 3L to t3), repository.getFollowUpdatedAtMap(1L, listOf(2L, 3L, 9L)))
        assertTrue(repository.getFollowUpdatedAtMap(1L, emptyList()).isEmpty())
        assertTrue(repository.getFollowUpdatedAtMap(1L, listOf(9L, 10L)).isEmpty())
    }

    @Test
    fun findFollow_existsAndNull() {
        val t = LocalDateTime.of(2025, 6, 1, 12, 0, 0)
        addFollow(1L, 2L, specialFollow = true, updatedAt = t)

        val row = repository.findFollow(1L, 2L)
        assertNotNull(row)
        assertEquals(1L, row!!.userId)
        assertEquals(2L, row.followUserId)
        assertTrue(row.specialFollow)
        assertEquals(t, row.updatedAt)
        assertNull(repository.findFollow(1L, 9L), "不存在的关注对返回 null")
        assertNull(repository.findFollow(2L, 1L), "反向组合 (2,1) 不存在")
    }

    @Test
    fun setSpecialFollow_toggleAndBaselines() {
        addFollow(1L, 2L, specialFollow = false)

        assertTrue(repository.setSpecialFollow(1L, 2L, true))
        assertTrue(repository.findFollow(1L, 2L)!!.specialFollow)
        assertTrue(repository.setSpecialFollow(1L, 2L, false))
        assertFalse(repository.findFollow(1L, 2L)!!.specialFollow)
        // PostgreSQL 按匹配行计数，即使值没变也会返回成功。
        assertTrue(repository.setSpecialFollow(1L, 2L, false))
        assertFalse(repository.setSpecialFollow(1L, 9L, true))
        assertEquals(0, countFollow(1L, 9L))
        assertEquals(1, totalFollowRows())
    }

    @Test
    fun getSpecialFollowedTargetIds_onlySpecialFollowsInTargets() {
        addFollow(1L, 2L, specialFollow = true)
        addFollow(1L, 3L, specialFollow = false)

        assertEquals(setOf(2L), repository.getSpecialFollowedTargetIds(1L, listOf(2L, 3L, 9L)))
        assertEquals(setOf(2L), repository.getSpecialFollowedTargetIds(1L, listOf(2L)))
        assertTrue(repository.getSpecialFollowedTargetIds(1L, emptyList()).isEmpty())
        assertTrue(repository.getSpecialFollowedTargetIds(9L, listOf(2L)).isEmpty())
    }

    @Test
    fun getSpecialFollowerIds_returnsAllSpecialFollowers() {
        addFollow(1L, 5L, specialFollow = true)
        addFollow(2L, 5L, specialFollow = false)
        addFollow(3L, 5L, specialFollow = true)

        assertEquals(setOf(1L, 3L), repository.getSpecialFollowerIds(5L).toSet())
        assertTrue(repository.getSpecialFollowerIds(9L).isEmpty(), "无特关粉丝返回空列表")
    }

    @Test
    fun getFansUpdatedAtMap_partialHitAndEmptyGuard() {
        val t1 = LocalDateTime.of(2025, 7, 1, 8, 0, 0)
        val t3 = LocalDateTime.of(2025, 7, 2, 9, 0, 0)
        addFollow(1L, 2L, updatedAt = t1)
        addFollow(3L, 2L, updatedAt = t3)

        assertEquals(mapOf(1L to t1), repository.getFansUpdatedAtMap(listOf(1L, 9L), 2L))
        assertTrue(repository.getFansUpdatedAtMap(emptyList(), 2L).isEmpty())
        assertTrue(repository.getFansUpdatedAtMap(listOf(9L), 2L).isEmpty())
    }

    @Test
    fun getFollowedTargetIds_subsetAndEmptyGuard() {
        addFollow(1L, 2L)
        addFollow(1L, 3L)

        assertEquals(setOf(2L), repository.getFollowedTargetIds(1L, listOf(2L, 9L)))
        assertEquals(setOf(2L, 3L), repository.getFollowedTargetIds(1L, listOf(2L, 3L)))
        assertTrue(repository.getFollowedTargetIds(1L, emptyList()).isEmpty())
        assertTrue(repository.getFollowedTargetIds(9L, listOf(2L)).isEmpty())
    }

    @Test
    fun getFollowerTargetIds_subsetAndEmptyGuard() {
        addFollow(1L, 2L)
        addFollow(3L, 2L)

        assertEquals(setOf(1L), repository.getFollowerTargetIds(listOf(1L, 9L), 2L))
        assertEquals(setOf(1L, 3L), repository.getFollowerTargetIds(listOf(1L, 3L), 2L))
        assertTrue(repository.getFollowerTargetIds(emptyList(), 2L).isEmpty())
        assertTrue(repository.getFollowerTargetIds(listOf(1L), 9L).isEmpty())
    }

    @Test
    fun isFollowing_andIsSpecialFollowing() {
        addFollow(1L, 2L, specialFollow = false)
        addFollow(1L, 3L, specialFollow = true)

        assertTrue(repository.isFollowing(1L, 2L))
        assertTrue(repository.isFollowing(1L, 3L))
        assertFalse(repository.isFollowing(1L, 9L))
        assertFalse(repository.isFollowing(2L, 1L), "反向组合不命中")
        assertFalse(repository.isSpecialFollowing(1L, 2L), "普通关注不是特关")
        assertTrue(repository.isSpecialFollowing(1L, 3L))
        assertFalse(repository.isSpecialFollowing(1L, 9L))
    }

    @Test
    fun findByUserIdOrDefault_returnsEntityOrUnknown() {
        val a = addUser("fbyid", "fbyid@example.com")

        val found = userService.findByUserIdOrDefault(a.userId)
        assertEquals(a.userId, found.userId)
        assertEquals("fbyid", found.userName)
        assertEquals("fbyid@example.com", found.email)

        val unknown = userService.findByUserIdOrDefault(999L)
        assertEquals(UserEntity.UNKNOWN, unknown, "未命中回退 UserEntity.UNKNOWN 单例")
    }

    @Test
    fun get_returnsMaaUserInfoOrNull() {
        addUser("pub", "pub@example.com", status = 1, followingCount = 2, fansCount = 3)
        addUser("inactive", "inactive@example.com", status = 0)

        val info = userService.get(1L)!!
        assertEquals("1", info.id)
        assertEquals("pub", info.userName)
        assertTrue(info.activated, "status==1 视为已激活")
        assertEquals(2, info.followingCount)
        assertEquals(3, info.fansCount)

        assertFalse(userService.get(2L)!!.activated)
        assertNull(userService.get(999L))
        assertNull(userService.get(0L))
    }

    @Test
    fun search_byUserNameHitSortAndPagination() {
        val alice = addUser("alice", "alice@example.com", fansCount = 5)
        val alicia = addUser("alicia", "alicia@example.com", fansCount = 10)
        addUser("bob", "bob@example.com", fansCount = 3)
        val under = addUser("a_b", "a_b@example.com", fansCount = 7)
        val percent = addUser("c%d", "c%d@example.com", fansCount = 8)

        assertEquals(
            listOf(alicia.userId, alice.userId),
            userService.search("ali", 0, 10).map { it.userId },
        )
        assertEquals(listOf(alicia.userId), userService.search("ali", 0, 1).map { it.userId })
        assertEquals(listOf(alice.userId), userService.search("ali", 1, 1).map { it.userId })
        assertTrue(userService.search("ali", 10, 1).isEmpty(), "offset 越界返回空")
        assertTrue(userService.search("zzz", 0, 10).isEmpty())
        assertEquals(5, userService.search("", 0, 10).size)
        assertEquals(listOf(under.userId), userService.search("_", 0, 10).map { it.userId })
        assertEquals(listOf(percent.userId), userService.search("%", 0, 10).map { it.userId })
        assertEquals(listOf(under.userId), userService.search("a_", 0, 10).map { it.userId })
        assertEquals(listOf(percent.userId), userService.search("c%", 0, 10).map { it.userId })
    }

    @Test
    fun findByUserIdOrDefaultInCache_cachesAndInvalidates() {
        // 清理缓存，避免静态缓存跨用例污染
        InternalComposeCache.invalidateMaaUserById("1")
        val user = addUser("cached", "cached@example.com")

        val first = userService.findByUserIdOrDefaultInCache(user.userId)
        assertEquals(user.userId, first.userId)
        assertNotNull(InternalComposeCache.getMaaUserCache(user.userId.toString()), "首次调用后应命中缓存")

        repository.deleteById(user.userId)
        val second = userService.findByUserIdOrDefaultInCache(user.userId)
        assertEquals(user.userId, second.userId)

        InternalComposeCache.invalidateMaaUserById(user.userId.toString())
        val third = userService.findByUserIdOrDefaultInCache(user.userId)
        assertEquals(0L, third.userId)
        assertNotNull(InternalComposeCache.getMaaUserCache(user.userId.toString()))

        InternalComposeCache.invalidateMaaUserById(user.userId.toString())
    }
}
