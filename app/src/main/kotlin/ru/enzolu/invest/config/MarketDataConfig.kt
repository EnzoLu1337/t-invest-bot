package ru.enzolu.invest.config

import java.net.http.HttpClient
import java.time.Clock
import java.time.Duration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.marketdata.cbr.CbrClient
import ru.enzolu.invest.marketdata.moex.MoexIssClient

@Configuration(proxyBeanMethods = false)
class MarketDataConfig {

    @Bean
    fun moex(properties: MarketProperties, clock: Clock): MoexPort =
        MoexIssClient(restClientBuilder(), properties.moexBaseUrl, clock)

    @Bean
    fun cbr(properties: MarketProperties): CbrPort = CbrClient(restClientBuilder(), properties.cbrBaseUrl)

    /** A new builder per client: `RestClient.Builder` is mutable. Redirects stay off (JDK default). */
    private fun restClientBuilder(): RestClient.Builder {
        val http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()
        val requestFactory = JdkClientHttpRequestFactory(http).apply { setReadTimeout(READ_TIMEOUT) }
        return RestClient.builder().requestFactory(requestFactory)
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)
        val READ_TIMEOUT: Duration = Duration.ofSeconds(30)
    }
}
