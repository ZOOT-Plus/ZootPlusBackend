package plus.maa.backend.config

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import org.springframework.http.client.reactive.ClientHttpConnector
import org.springframework.http.client.reactive.ReactorClientHttpConnector
import org.springframework.http.codec.ClientCodecConfigurer
import org.springframework.http.codec.json.KotlinSerializationJsonDecoder
import org.springframework.http.codec.json.KotlinSerializationJsonEncoder
import org.springframework.web.reactive.function.client.ExchangeStrategies
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.support.WebClientAdapter
import org.springframework.web.service.invoker.HttpServiceProxyFactory
import org.springframework.web.service.invoker.createClient
import plus.maa.backend.common.serialization.defaultJson
import plus.maa.backend.repository.GithubRepository
import reactor.netty.http.client.HttpClient
import java.time.Duration

@Configuration
class HttpInterfaceConfig {
    @Bean
    fun githubRepository(): GithubRepository = buildGithubRepository(
        ReactorClientHttpConnector(HttpClient.create().proxyWithSystemProperties().responseTimeout(Duration.ofSeconds(30))),
    )

    @OptIn(ExperimentalSerializationApi::class)
    internal fun buildGithubRepository(connector: ClientHttpConnector): GithubRepository {
        val json = Json(defaultJson) {
            namingStrategy = JsonNamingStrategy.SnakeCase
        }

        val client = WebClient.builder()
            .baseUrl("https://api.github.com")
            .exchangeStrategies(
                ExchangeStrategies
                    .builder()
                    .codecs { codecs: ClientCodecConfigurer ->
                        codecs.defaultCodecs()
                            .kotlinSerializationJsonEncoder(KotlinSerializationJsonEncoder(json))
                        codecs.defaultCodecs()
                            .kotlinSerializationJsonDecoder(KotlinSerializationJsonDecoder(json))
                        // 最大 20MB
                        codecs.defaultCodecs().maxInMemorySize(20 * 1024 * 1024)
                    }
                    .build(),
            )
            .clientConnector(connector)
            .defaultHeaders { headers: HttpHeaders ->
                headers.add("Accept", "application/vnd.github+json")
                headers.add("X-GitHub-Api-Version", "2022-11-28")
            }
            .build()
        return HttpServiceProxyFactory.builderFor(WebClientAdapter.create(client))
            .build()
            .createClient<GithubRepository>()
    }
}
