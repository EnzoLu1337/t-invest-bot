package ru.enzolu.invest.config

import java.net.http.HttpClient
import java.time.Clock
import java.time.Duration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import ru.enzolu.invest.broker.tinvest.TinvestTls
import ru.enzolu.invest.marketdata.cbr.CbrClient
import ru.enzolu.invest.marketdata.moex.MoexCandidateBoard
import ru.enzolu.invest.marketdata.moex.MoexIssClient
import ru.enzolu.invest.marketdata.moex.PublicResearchPages

@Configuration(proxyBeanMethods = false)
class MarketDataConfig {

    @Bean
    fun researchPages(clock: Clock) = PublicResearchPages(
        marketDataRestClientBuilder(readTimeout = Duration.ofSeconds(10)),
        marketDataRestClientBuilder(moexHttpClient(), Duration.ofSeconds(10)),
        clock,
    )

    @Bean
    fun candidateBoard(properties: MarketProperties) = MoexCandidateBoard(
        marketDataRestClientBuilder(moexHttpClient(), Duration.ofSeconds(10)), properties.moexBaseUrl,
    )

    @Bean
    fun moex(properties: MarketProperties, clock: Clock): MoexIssClient {
        val http = moexHttpClient()
        return MoexIssClient(marketDataRestClientBuilder(http), properties.moexBaseUrl, clock,
            marketDataRestClientBuilder(http, Duration.ofSeconds(10)))
    }

    @Bean
    fun cbr(properties: MarketProperties): CbrClient = CbrClient(marketDataRestClientBuilder(), properties.cbrBaseUrl)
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
internal fun marketDataRestClientBuilder(
    http: HttpClient = marketDataHttpClientBuilder().build(),
    readTimeout: Duration = READ_TIMEOUT,
): RestClient.Builder {
    val requestFactory = JdkClientHttpRequestFactory(http).apply {
        setReadTimeout(readTimeout)
        enableCompression(false)
    }
    return RestClient.builder().requestFactory(requestFactory)
}
