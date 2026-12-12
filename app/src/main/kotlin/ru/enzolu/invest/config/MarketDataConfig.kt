package ru.enzolu.invest.config

import java.net.http.HttpClient
import java.time.Clock
import java.time.Duration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import ru.enzolu.invest.broker.tinvest.TinvestTls
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.marketdata.cbr.CbrClient
import ru.enzolu.invest.marketdata.moex.MoexIssClient

@Configuration(proxyBeanMethods = false)
class MarketDataConfig {

    @Bean
    fun moex(properties: MarketProperties, clock: Clock): MoexPort =
        MoexIssClient(marketDataRestClientBuilder(moexHttpClient()), properties.moexBaseUrl, clock)

    @Bean
    fun cbr(properties: MarketProperties): CbrPort = CbrClient(marketDataRestClientBuilder(), properties.cbrBaseUrl)
}

private val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)
private val READ_TIMEOUT: Duration = Duration.ofSeconds(30)

internal fun moexHttpClient(): HttpClient = marketDataHttpClientBuilder()
    .sslContext(TinvestTls.sslContext())
    .build()

private fun marketDataHttpClientBuilder(): HttpClient.Builder = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT)

/**
 * A new builder per client: `RestClient.Builder` is mutable. Redirects stay off (JDK default).
 *
 * Compression stays off: with it the factory sends `Accept-Encoding: gzip, deflate` and inflates `deflate` as zlib,
 * but cbr.ru (behind ddos-guard) answers with raw deflate, so every CBR read failed with `ZipException`.
 */
internal fun marketDataRestClientBuilder(http: HttpClient = marketDataHttpClientBuilder().build()): RestClient.Builder {
    val requestFactory = JdkClientHttpRequestFactory(http).apply {
        setReadTimeout(READ_TIMEOUT)
        enableCompression(false)
    }
    return RestClient.builder().requestFactory(requestFactory)
}
