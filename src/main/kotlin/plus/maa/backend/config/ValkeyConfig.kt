package plus.maa.backend.config

import io.valkey.ConnectionPoolConfig
import io.valkey.DefaultJedisClientConfig
import io.valkey.HostAndPort
import io.valkey.JedisPooled
import io.valkey.util.JedisURIHelper
import kotlinx.serialization.Serializable
import java.net.URI
import java.time.Duration
import javax.net.ssl.SSLParameters

@Serializable
class ValkeyConfig(
    val host: String = "localhost",
    val port: Int = 6379,
    val username: String? = null,
    val password: String? = null,
    val database: Int = 0,
    val url: String? = null,
    val timeout: Int = 2000,
    val connectTimeout: Int = 2000,
    val ssl: Boolean = false,
) {
    fun valkey(): JedisPooled {
        val uri = url?.takeIf(String::isNotBlank)?.let {
            val parsed = runCatching { URI(it) }.getOrNull()
            require(parsed?.scheme in setOf("redis", "rediss") && parsed?.host != null) { "valkey.url 无效" }
            parsed
        }
        val client = DefaultJedisClientConfig.builder()
            .connectionTimeoutMillis(connectTimeout)
            .socketTimeoutMillis(timeout)
            .ssl(ssl || uri?.scheme == "rediss")
            .sslParameters(SSLParameters().apply { endpointIdentificationAlgorithm = "HTTPS" })
        val address = if (uri == null) {
            client.user(username).password(password?.takeUnless(String::isBlank)).database(database)
            HostAndPort(host, port)
        } else {
            // 兼容 redis://password@host，不带冒号时整段都是密码。
            client.user(uri.userInfo?.substringBefore(':', "")?.ifEmpty { null })
                .password(uri.userInfo?.substringAfter(':')?.takeUnless(String::isBlank))
                .database(JedisURIHelper.getDBIndex(uri))
            HostAndPort(uri.host, if (uri.port == -1) 6379 else uri.port)
        }
        return JedisPooled(address, client.build(), ConnectionPoolConfig().apply { setMaxWait(Duration.ofMillis(timeout.toLong())) })
    }
}
