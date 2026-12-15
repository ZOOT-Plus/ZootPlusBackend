package plus.maa.backend.repository.ktorm

import io.mockk.every
import io.mockk.mockk
import org.jdbi.v3.core.statement.UnableToExecuteStatementException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.postgresql.util.PSQLException
import plus.maa.backend.cache.InternalComposeCache
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.PageRequest
import plus.maa.backend.controller.request.user.RegisterDTO
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.MaaUser
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.service.UserService
import java.time.Instant
import java.time.LocalDateTime

class UserRepositoryTest : TestDbSupport() {
    private val repository = UserRepository(jdbi)

    private val userService by lazy { UserService(repository, mockk(), mockk(), mockk(), mockk()) }
    private val time = Instant.parse("2024-04-04T04:04:04.456Z")

    private fun addUser(name: String, status: Int = 1, followingCount: Int = 0, fansCount: Int = 0) = repository.insertEntity(
        UserEntity(
            userName = name,
            email = "$name@example.com",
            password = "password",
            status = status,
            pwdUpdateTime = time,
            followingCount = followingCount,
            fansCount = fansCount,
        ),
    )

    @Test
    fun registrationGeneratesANewIdAndPersistsAllFields() {
        val user = MaaUser(
            userId = "42",
            userName = "alice",
            email = "alice@example.com",
            password = "pwd",
            status = 1,
            pwdUpdateTime = time,
            followingCount = 6,
            fansCount = 8,
        )
        val entity = repository.createFromMaaUser(user)
        assertEquals(0L, entity.userId)
        repository.insertEntity(entity)
        assertTrue(entity.userId > 0)
        assertEquals(UserEntity(entity.userId, "alice", "alice@example.com", "pwd", 1, time, 6, 8), repository.findByEmail(user.email))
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
        val service =
            UserService(repository, mockk(relaxUnitFun = true), mockk { every { encode(any()) } returns "encoded" }, mockk(), mockk())
        val error = assertThrows(MaaResultException::class.java) {
            service.register(RegisterDTO(existing.email, "another", "password", "ABC123"))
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
        val edited = UserEntity(42, "new", "new@example.com", "changed", 1, time.plusSeconds(1), 3, 4)
        repository.save(edited)
        assertEquals(setOf(edited, generated), repository.findAllById(listOf(1, 42, 99)).toSet())
        assertTrue(repository.findAllById(emptyList()).isEmpty())
    }

    @Test
    fun repeatedFollowAndUnfollowChangeBothCountersOnlyOnce() {
        val a = addUser("a").userId
        val b = addUser("b").userId
        repeat(2) { repository.follow(a, b) }
        assertFalse(repository.findFollow(a, b)!!.specialFollow)
        assertEquals(1, repository.findById(a)!!.followingCount)
        assertEquals(1, repository.findById(b)!!.fansCount)

        repeat(2) { repository.unfollow(a, b) }
        assertNull(repository.findFollow(a, b))
        assertEquals(0, repository.findById(a)!!.followingCount)
        assertEquals(0, repository.findById(b)!!.fansCount)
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
    fun followPagesIncludeSpecialFollowsButOmitDeletedUsers() {
        val a = addUser("a")
        val b = addUser("b")
        val c = addUser("c")
        insertFollow(a.userId, c.userId, specialFollow = true)
        insertFollow(a.userId, b.userId)
        insertFollow(b.userId, c.userId)
        val first = repository.follows(a.userId, PageRequest(0, 1))
        assertEquals(2L, first.total)
        assertEquals(listOf(b), first.items)
        assertEquals(listOf(c), repository.follows(a.userId, PageRequest(1, 1)).items)
        assertEquals(listOf(a, b), repository.fans(c.userId, PageRequest(0, 10)).items)

        repository.deleteById(b.userId)
        val remaining = repository.follows(a.userId, PageRequest(0, 10))
        assertEquals(1L, remaining.total)
        assertEquals(listOf(c), remaining.items)
    }

    @Test
    fun relationQueriesRespectDirectionTargetsAndSpecialStatus() {
        val date = LocalDateTime.of(2025, 5, 1, 10, 0, 0, 123_000_000)
        insertFollow(1, 2, specialFollow = true, updatedAt = date)
        insertFollow(1, 3)
        insertFollow(1, 4, specialFollow = true)
        insertFollow(5, 1, updatedAt = date.plusDays(1))
        insertFollow(6, 1, specialFollow = true)

        val targets = listOf(2L, 3L, 5L, 9L)
        assertEquals(setOf(2L, 3L), repository.getFollowedTargetIds(1, targets))
        assertEquals(setOf(2L), repository.getSpecialFollowedTargetIds(1, targets))
        assertEquals(setOf(5L), repository.getFollowerTargetIds(targets, 1))
        assertEquals(listOf(6L), repository.getSpecialFollowerIds(1))
        assertEquals(mapOf(2L to date), repository.getFollowUpdatedAtMap(1, listOf(2, 5)))
        assertEquals(mapOf(5L to date.plusDays(1)), repository.getFansUpdatedAtMap(targets, 1))
    }

    @Test
    fun emptyTargetsNeverMatchAnyFollow() {
        insertFollow(1, 2, specialFollow = true)
        assertTrue(repository.getFollowedTargetIds(1, emptyList()).isEmpty())
        assertTrue(repository.getSpecialFollowedTargetIds(1, emptyList()).isEmpty())
        assertTrue(repository.getFollowerTargetIds(emptyList(), 2).isEmpty())
        assertTrue(repository.getFollowUpdatedAtMap(1, emptyList()).isEmpty())
        assertTrue(repository.getFansUpdatedAtMap(emptyList(), 2).isEmpty())
    }

    @Test
    fun specialStatusCanOnlyChangeOnAnExistingFollow() {
        insertFollow(1, 2)
        assertTrue(repository.isFollowing(1, 2))
        assertFalse(repository.isFollowing(2, 1))
        assertFalse(repository.isSpecialFollowing(1, 2))
        assertTrue(repository.setSpecialFollow(1, 2, true))
        assertTrue(repository.isSpecialFollowing(1, 2))
        assertTrue(repository.setSpecialFollow(1, 2, false))
        assertFalse(repository.isSpecialFollowing(1, 2))
        assertFalse(repository.setSpecialFollow(2, 1, true))
    }

    @Test
    fun userInfoIncludesActivationAndCounts() {
        val user = addUser("pub", followingCount = 2, fansCount = 3)
        val inactive = addUser("inactive", status = 0)
        val info = userService.get(user.userId)!!
        assertEquals(user.userId.toString(), info.id)
        assertEquals(user.userName, info.userName)
        assertTrue(info.activated)
        assertEquals(2, info.followingCount)
        assertEquals(3, info.fansCount)
        assertFalse(userService.get(inactive.userId)!!.activated)
        assertNull(userService.get(999))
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
    fun cachedUserFallsBackToUnknownAfterDeletionAndInvalidation() {
        val user = addUser("cached")
        val key = user.userId.toString()
        InternalComposeCache.invalidateMaaUserById(key)
        try {
            assertEquals(user, userService.findByUserIdOrDefaultInCache(user.userId))
            repository.deleteById(user.userId)
            assertEquals(user, userService.findByUserIdOrDefaultInCache(user.userId))
            InternalComposeCache.invalidateMaaUserById(key)
            assertEquals(UserEntity.UNKNOWN, userService.findByUserIdOrDefaultInCache(user.userId))
        } finally {
            InternalComposeCache.invalidateMaaUserById(key)
        }
    }
}
