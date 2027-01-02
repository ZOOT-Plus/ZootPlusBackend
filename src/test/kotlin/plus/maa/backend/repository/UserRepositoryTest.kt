package plus.maa.backend.repository

import io.mockk.mockk
import org.jdbi.v3.core.statement.UnableToExecuteStatementException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.postgresql.util.PSQLException
import plus.maa.backend.cache.LocalCaches
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.PageRequest
import plus.maa.backend.controller.request.user.RegisterDTO
import plus.maa.backend.controller.response.user.MaaUserInfo
import plus.maa.backend.controller.response.user.RelationType
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.service.UserService
import plus.maa.backend.service.follow.UserFollowService
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class UserRepositoryTest : TestDbSupport() {
    private val repository = UserRepository(jdbi)

    private val caches = LocalCaches()
    private val userService by lazy { UserService(repository, mockk(relaxUnitFun = true), mockk(), caches) }
    private val time = Instant.parse("2024-04-04T04:04:04.456Z")

    private fun addUser(name: String, status: Int = 1, followingCount: Int = 0, fansCount: Int = 0) = repository.insertEntity(
        UserEntity(
            userName = name,
            email = "$name@example.com",
            password = "password",
            activated = status > 0,
            pwdUpdateTime = time,
            followingCount = followingCount,
            fansCount = fansCount,
        ),
    )

    @Test
    fun registrationGeneratesANewIdAndPersistsAllFields() {
        val user = UserEntity(
            userId = 42,
            userName = "alice",
            email = "alice@example.com",
            password = "pwd",
            activated = true,
            pwdUpdateTime = time,
            followingCount = 6,
            fansCount = 8,
        )
        val entity = repository.register(user)
        assertEquals(1L, entity.userId)
        assertEquals(user.copy(userId = entity.userId), repository.findByEmail(user.email))
        assertNull(repository.findByEmail("Alice@example.com"))
    }

    @Test
    fun emailIsUniqueButDisplayNamesCanRepeat() {
        val user = addUser("alice")
        repository.insertEntity(user.copy(userId = 0, email = "other@example.com"))
        assertTrue(repository.existsByUserName("alice"))
        assertFalse(repository.existsByUserName("bob"))
        val error = assertThrows(UnableToExecuteStatementException::class.java) { addUser("alice") }
        assertEquals("23505", (error.cause as PSQLException).sqlState)
    }

    @Test
    fun duplicateEmailAtRegistrationReturnsUserExists() {
        val existing = addUser("alice")
        val error = assertThrows(MaaResultException::class.java) {
            userService.register(RegisterDTO(existing.email, "another", "password", "ABC123"))
        }
        assertEquals(MaaStatusCode.MAA_USER_EXISTS, error.status)
        assertEquals(existing, repository.findById(existing.userId))
    }

    @Test
    fun saveKeepsExplicitIdsAndUpdatesAllFields() {
        val explicit = UserEntity(userId = 42, userName = "old", email = "old@example.com", pwdUpdateTime = time)
        repository.save(explicit)
        assertEquals(explicit, repository.findById(42L))
        val generated = repository.save(explicit.copy(userId = 0, email = "other@example.com"))
        assertEquals(1L, generated.userId)
        val edited = UserEntity(42, "new", "new@example.com", "changed", true, time.plusSeconds(1), 3, 4)
        repository.save(edited)
        assertEquals(setOf(edited, generated), repository.findAllById(listOf(1, 42, 99)).toSet())
        assertTrue(repository.findAllById(emptyList()).isEmpty())
    }

    @Test
    fun repeatedFollowAndUnfollowChangeBothCountersOnlyOnce() {
        val a = addUser("a").userId
        val b = addUser("b").userId
        assertSqlCount(3) { repository.follow(a, b) }
        assertFalse(repository.findFollow(a, b)!!.specialFollow)
        repository.setSpecialFollow(a, b, true)
        val original = repository.findFollow(a, b)
        assertSqlCount(1) { repository.follow(a, b) }
        assertEquals(original, repository.findFollow(a, b))
        assertEquals(1, repository.findById(a)!!.followingCount)
        assertEquals(1, repository.findById(b)!!.fansCount)

        assertSqlCount(3) { repository.unfollow(a, b) }
        assertSqlCount(1) { repository.unfollow(a, b) }
        assertNull(repository.findFollow(a, b))
        assertEquals(0, repository.findById(a)!!.followingCount)
        assertEquals(0, repository.findById(b)!!.fansCount)
    }

    @Test
    fun concurrentDuplicatesInBothDirectionsChangeEachCounterOnce() {
        val a = addUser("a")
        val b = addUser("b")

        fun runBothWays(change: (Long, Long) -> Unit) {
            val ready = CyclicBarrier(4)
            Executors.newVirtualThreadPerTaskExecutor().use { pool ->
                List(4) { i ->
                    pool.submit {
                        jdbi.useHandle<Exception> {
                            ready.await(10, TimeUnit.SECONDS)
                            if (i % 2 == 0) change(a.userId, b.userId) else change(b.userId, a.userId)
                        }
                    }
                }.forEach { it.get(15, TimeUnit.SECONDS) }
            }
        }

        runBothWays(repository::follow)
        assertEquals(a.copy(followingCount = 1, fansCount = 1), repository.findById(a.userId))
        assertEquals(b.copy(followingCount = 1, fansCount = 1), repository.findById(b.userId))
        runBothWays(repository::unfollow)
        assertEquals(a, repository.findById(a.userId))
        assertEquals(b, repository.findById(b.userId))
    }

    @Test
    fun followRollsBackRelationshipAndCountersWhenLastUpdateFails() {
        val follower = addUser("follower")
        val author = addUser("author", fansCount = Int.MAX_VALUE)
        val error = assertThrows(UnableToExecuteStatementException::class.java) {
            repository.follow(follower.userId, author.userId)
        }
        assertEquals("22003", (error.cause as PSQLException).sqlState)
        assertNull(repository.findFollow(follower.userId, author.userId))
        assertEquals(follower, repository.findById(follower.userId))
        assertEquals(author, repository.findById(author.userId))
    }

    @Test
    fun followPagesUseTheListedDirectionForTimeButTheViewersDirectionForSpecialFollow() {
        val service = UserFollowService(repository)
        val me = addUser("viewer").userId
        val mutual = addUser("mutual", followingCount = 3, fansCount = 4).userId
        val inactive = addUser("inactive", status = 0).userId
        val fan = addUser("fan").userId
        val outgoing = LocalDateTime.of(2025, 5, 1, 10, 0, 0, 123_000_000)
        val incoming = outgoing.plusDays(1)
        val zone = ZoneId.systemDefault()
        insertFollow(me, inactive, updatedAt = outgoing)
        insertFollow(me, mutual, specialFollow = true, updatedAt = outgoing)
        insertFollow(fan, me, specialFollow = true, updatedAt = incoming)
        insertFollow(mutual, me, updatedAt = incoming)

        val first = assertSqlCount(2) { service.getFollowingList(me, PageRequest(0, 1)) }
        val expected = MaaUserInfo(
            mutual.toString(),
            "mutual",
            activated = true,
            followingCount = 3,
            fansCount = 4,
            relation = RelationType.MUTUAL,
            specialFollow = true,
            followedAt = outgoing.atZone(zone).toInstant(),
        )
        assertEquals(2L, first.total)
        assertEquals(listOf(expected), first.items)
        val next = service.getFollowingList(me, PageRequest(1, 1))
        assertEquals(listOf(inactive.toString()), next.items.map { it.id })
        assertEquals(RelationType.FOLLOWING, next.items.single().relation)

        val fans = assertSqlCount(1) { service.getFansList(me, PageRequest(0, 10)) }
        val since = incoming.atZone(zone).toInstant()
        assertEquals(
            listOf(
                expected.copy(followedAt = since),
                MaaUserInfo(fan.toString(), "fan", activated = true, relation = RelationType.FOLLOWED_BY, followedAt = since),
            ),
            fans.items,
        )

        repository.deleteById(mutual)
        val remaining = service.getFollowingList(me, PageRequest(0, 1))
        assertEquals(1L, remaining.total)
        assertEquals(next.items, remaining.items)
        assertEquals(1L, service.getFansList(me, PageRequest(1, 1)).total)
    }

    @Test
    fun profilesResolveBothDirectionsInOneQueryAndPreserveBatchOrder() {
        val me = addUser("viewer")
        val mutual = addUser("mutual", followingCount = 3, fansCount = 4)
        val inactive = addUser("inactive", status = 0)
        val fan = addUser("fan")
        val stranger = addUser("stranger")
        insertFollow(me.userId, mutual.userId, specialFollow = true)
        insertFollow(mutual.userId, me.userId)
        insertFollow(me.userId, inactive.userId)
        insertFollow(fan.userId, me.userId, specialFollow = true)

        val expected = MaaUserInfo(mutual).copy(relation = RelationType.MUTUAL, specialFollow = true)
        assertEquals(expected, assertSqlCount(1) { userService.getWithRelation(mutual.userId, me.userId) })
        val ids = listOf(fan.userId, mutual.userId, 999L, me.userId, inactive.userId, stranger.userId, mutual.userId)
        val batch = assertSqlCount(1) { userService.getBatchUserInfos(ids, me.userId) }
        assertEquals(
            listOf(
                MaaUserInfo(fan).copy(relation = RelationType.FOLLOWED_BY),
                expected,
                MaaUserInfo(me).copy(relation = RelationType.SELF),
                MaaUserInfo(inactive).copy(relation = RelationType.FOLLOWING),
                MaaUserInfo(stranger).copy(relation = RelationType.NONE),
                expected,
            ),
            batch,
        )
        assertEquals(MaaUserInfo(mutual), userService.getWithRelation(mutual.userId, null))
        assertEquals(listOf(MaaUserInfo(fan)), userService.getBatchUserInfos(listOf(999L, fan.userId), null))
        assertTrue(assertSqlCount(0) { userService.getBatchUserInfos(emptyList(), me.userId) }.isEmpty())
        val error = assertThrows(MaaResultException::class.java) { userService.getWithRelation(999, me.userId) }
        assertEquals(MaaStatusCode.USER_PROFILE_NOT_FOUND, error.status)
    }

    @Test
    fun specialStatusCanOnlyChangeOnAnExistingFollow() {
        insertFollow(1, 2)
        assertTrue(repository.isFollowing(1, 2))
        assertFalse(repository.isFollowing(2, 1))
        assertTrue(repository.setSpecialFollow(1, 2, true))
        assertEquals(listOf(1L), repository.getSpecialFollowerIds(2))
        assertTrue(repository.setSpecialFollow(1, 2, false))
        assertFalse(repository.findFollow(1, 2)!!.specialFollow)
        assertFalse(repository.setSpecialFollow(2, 1, true))
    }

    @Test
    fun userInfoIncludesActivationAndCounts() {
        val user = addUser("pub", followingCount = 2, fansCount = 3)
        val inactive = addUser("inactive", status = 0)
        val info = userService.getProfile(user.userId)
        assertEquals(user.userId.toString(), info.id)
        assertEquals(user.userName, info.userName)
        assertTrue(info.activated)
        assertEquals(2, info.followingCount)
        assertEquals(3, info.fansCount)
        assertFalse(userService.getProfile(inactive.userId).activated)
        val error = assertThrows(MaaResultException::class.java) { userService.getProfile(999) }
        assertEquals(MaaStatusCode.USER_PROFILE_NOT_FOUND, error.status)
    }

    @Test
    fun searchOrdersByFansAndTreatsWildcardsLiterally() {
        val alice = addUser("alice", fansCount = 5)
        val alicia = addUser("alicia", fansCount = 10)
        val under = addUser("a_b")
        val percent = addUser("c%d")

        assertEquals(listOf(alicia, alice), userService.search("ali", 0, 10))
        assertEquals(listOf(alice), userService.search("ali", 1, 1))
        assertTrue(userService.search("ali", 2, 1).isEmpty())
        assertEquals(listOf(under), userService.search("_", 0, 10))
        assertEquals(listOf(percent), userService.search("%", 0, 10))
    }

    @Test
    fun cachedNamesAreSharedWithinOneApplicationOnly() {
        val user = addUser("cached")
        val id = user.userId
        assertEquals(user.userName, userService.userName(id))
        repository.deleteById(id)
        assertEquals(user.userName, userService.userNames(listOf(id))[id])
        val other = UserService(repository, mockk(), mockk(), LocalCaches())
        assertEquals("未知用户", other.userName(id))
        caches.userNames.invalidate(id)
        assertEquals("未知用户", userService.userName(id))
    }
}
