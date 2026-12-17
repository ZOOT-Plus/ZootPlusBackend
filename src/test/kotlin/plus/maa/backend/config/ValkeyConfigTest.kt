package plus.maa.backend.config

import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ValkeyConfigTest {
    @Test
    fun blankPasswordSkipsAuthentication() {
        assertNull(authCommand { password = "" })
        assertNull(authCommand { password = "   " })
    }

    @Test
    fun blankUrlPasswordSkipsAuthenticationEvenWithConfiguredPassword() {
        assertNull(
            authCommand {
                password = "unused"
                url = URI("redis://:@$host:$port")
            },
        )
    }

    @Test
    fun configuredCredentialsAreSentUnchanged() {
        assertEquals(listOf("AUTH", " secret "), authCommand { password = " secret " })
        assertEquals(listOf("AUTH", "alice", "secret"), authCommand { url = URI("redis://alice:secret@$host:$port") })
    }

    private fun authCommand(configure: ValkeyConfig.() -> Unit): List<String>? =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val config = ValkeyConfig().apply {
                host = "127.0.0.1"
                port = server.localPort
                configure()
            }
            // 只模拟握手和 PING，记录客户端实际发出的 AUTH 命令。
            val auth = CompletableFuture.supplyAsync {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = socket.getInputStream().bufferedReader()
                    val output = socket.getOutputStream()
                    var credentials: List<String>? = null
                    do {
                        val size = input.readLine().removePrefix("*").toInt()
                        val args = List(size) {
                            input.readLine()
                            input.readLine()
                        }
                        if (args.first() == "AUTH") credentials = args
                        val reply = if (args.first() == "PING") "+PONG\r\n" else "+OK\r\n"
                        output.write(reply.encodeToByteArray())
                    } while (args.first() != "PING")
                    credentials
                }
            }
            config.valkey().use { client -> assertEquals("PONG", client.ping()) }
            auth.get(5, TimeUnit.SECONDS)
        }
}
