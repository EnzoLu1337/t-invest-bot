package ru.enzolu.invest.broker.tinvest

import io.grpc.ClientInterceptor
import io.grpc.Grpc
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.TlsChannelCredentials
import io.grpc.stub.MetadataUtils

object TinvestChannels {

    const val PRODUCTION_TARGET = "invest-public-api.tbank.ru:443"
    const val SANDBOX_TARGET = "sandbox-invest-public-api.tbank.ru:443"

    private const val DEFAULT_APP_NAME = "enzolu.invest"
    private const val MAX_INBOUND_MESSAGE_BYTES = 16 * 1024 * 1024
    private val AUTHORIZATION: Metadata.Key<String> = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)
    private val APP_NAME: Metadata.Key<String> = Metadata.Key.of("x-app-name", Metadata.ASCII_STRING_MARSHALLER)

    /** TLS channel to T-Invest. The token travels only in call metadata and is never part of a message or URL. */
    fun create(target: String, token: String, appName: String = DEFAULT_APP_NAME): ManagedChannel {
        require(token.isNotBlank()) { "TINVEST_TOKEN is not set" }
        val credentials = TlsChannelCredentials.newBuilder().trustManager(*TinvestTls.trustManagers()).build()
        return Grpc.newChannelBuilder(target, credentials)
            .intercept(authInterceptor(token, appName))
            .maxInboundMessageSize(MAX_INBOUND_MESSAGE_BYTES)
            .build()
    }

    fun authInterceptor(token: String, appName: String = DEFAULT_APP_NAME): ClientInterceptor =
        MetadataUtils.newAttachHeadersInterceptor(
            Metadata().apply {
                put(AUTHORIZATION, "Bearer $token")
                put(APP_NAME, appName)
            },
        )
}
