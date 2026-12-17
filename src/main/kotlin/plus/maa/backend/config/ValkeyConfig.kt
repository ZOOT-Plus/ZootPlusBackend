package plus.maa.backend.config

import io.valkey.ConnectionPoolConfig
import io.valkey.DefaultJedisClientConfig
import io.valkey.HostAndPort
import io.valkey.JedisPooled
import io.valkey.util.JedisURIHelper
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.net.URI
import java.time.Duration
import javax.net.ssl.SSLParameters

@Configuration(proxyBeanMethods = false)
@ConfigurationProperties("spring.data.redis")
class ValkeyConfig {
    var host = "localhost"
    var port = 6379
    var username: String? = null
    var password: String? = null
    var database = 0
    var url: URI? = null
    var timeout: Duration = Duration.ofSeconds(2)
    var connectTimeout: Duration = Duration.ofSeconds(2)
    val ssl = Ssl()

    class Ssl {
        var enabled = false
    }

    @Bean
    fun valkey(): JedisPooled {
        val uri = url
        val client = DefaultJedisClientConfig.builder()
            .connectionTimeoutMillis(connectTimeout.toMillis().toInt())
            .socketTimeoutMillis(timeout.toMillis().toInt())
            .ssl(ssl.enabled || uri?.scheme == "rediss")
            .sslParameters(SSLParameters().apply { endpointIdentificationAlgorithm = "HTTPS" })
        val address = if (uri == null) {
            client.user(username).password(password?.takeUnless(String::isBlank)).database(database)
            HostAndPort(host, port)
        } else {
            require(uri.scheme in setOf("redis", "rediss") && uri.host != null) { "Invalid spring.data.redis.url" }
            // Spring 也接受 redis://password@host，不带冒号时整段都是密码。
            client.user(uri.userInfo?.substringBefore(':', "")?.ifEmpty { null })
                .password(uri.userInfo?.substringAfter(':')?.takeUnless(String::isBlank))
                .database(JedisURIHelper.getDBIndex(uri))
            HostAndPort(uri.host, if (uri.port == -1) 6379 else uri.port)
        }
        return JedisPooled(address, client.build(), ConnectionPoolConfig().apply { setMaxWait(timeout) })
    }
}
