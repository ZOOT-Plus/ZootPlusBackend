package plus.maa.backend.controller

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.server.ResponseStatusException
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.ktorm.CopilotRepository
import plus.maa.backend.task.ArkLevelSyncTask
import plus.maa.backend.task.CopilotBackupTask
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class WebhookControllerTest {
    private val properties = MaaCopilotProperties().apply { webhook.levelSyncApiKey = "test" }
    private val request = MockHttpServletRequest("POST", "/webhook/copilots/sync")

    @Test
    fun `level webhooks require an API key and return an empty response after submitting the task`() {
        val levels = mockk<ArkLevelSyncTask>(relaxed = true)
        val mvc = MockMvcBuilders.standaloneSetup(WebhookController(properties, levels, mockk())).build()
        for (path in listOf("/webhook/levels/sync", "/webhook/levels/open-status/sync")) {
            mvc.perform(post(path)).andExpect(status().isUnauthorized)
            val result = mvc.perform(post(path).header("X-API-Key", "test")).andExpect(status().isOk).andReturn()
            assertFalse(result.request.isAsyncStarted)
            assertEquals("", result.response.contentAsString)
        }
        verify(exactly = 1) { levels.syncArkLevels() }
        verify(exactly = 1) { levels.updateOpenStatus() }
    }

    @Test
    fun `invalid key cannot trigger backup`() {
        val task = mockk<CopilotBackupTask>()
        val controller = WebhookController(properties, mockk(), task)
        val error = assertFailsWith<ResponseStatusException> { controller.syncCopilots(request) }
        assertEquals(HttpStatus.UNAUTHORIZED, error.statusCode)
        verify(exactly = 0) { task.backupCopilots() }
    }

    @Test
    fun `webhook and scheduler share one backup slot and release it on failure`() {
        val repository = mockk<CopilotRepository>()
        val task = CopilotBackupTask(properties, repository, mockk(), mockk())
        val controller = WebhookController(properties, mockk(), task)
        request.addHeader("X-API-Key", "test")
        assertFalse(task.backupCopilots())

        val workers = LinkedBlockingQueue<Thread>()
        val release = CountDownLatch(1)
        properties.backup.token = "test"
        every { repository.findAllByUploadTimeAfterOrDeleteTimeAfter(any(), any()) } answers {
            workers.add(Thread.currentThread())
            release.await(5, TimeUnit.SECONDS)
            error("simulated query failure")
        }

        controller.syncCopilots(request)
        val thread = checkNotNull(workers.poll(5, TimeUnit.SECONDS))
        try {
            assertFalse(task.backupCopilots())
            val error = assertFailsWith<MaaResultException> { controller.syncCopilots(request) }
            assertEquals(MaaStatusCode.BACKUP_UNAVAILABLE, error.status)
        } finally {
            release.countDown()
            thread.join(5000)
        }
        assertFalse(thread.isAlive)
        controller.syncCopilots(request)
        checkNotNull(workers.poll(5, TimeUnit.SECONDS)).join(5000)
        verify(exactly = 2) { repository.findAllByUploadTimeAfterOrDeleteTimeAfter(any(), any()) }
    }
}
