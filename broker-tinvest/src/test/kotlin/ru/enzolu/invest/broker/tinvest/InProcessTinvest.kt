package ru.enzolu.invest.broker.tinvest

import io.grpc.BindableService
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.ServerInterceptors
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder

/** In-process gRPC server with fake T-API services; the client channel sends the same auth metadata as production. */
class InProcessTinvest(vararg services: BindableService) : AutoCloseable {

    private val received = mutableListOf<Metadata>()
    val headers: List<Metadata> get() = received

    private val capture = object : ServerInterceptor {
        override fun <ReqT, RespT> interceptCall(
            call: ServerCall<ReqT, RespT>,
            headers: Metadata,
            next: ServerCallHandler<ReqT, RespT>,
        ): ServerCall.Listener<ReqT> {
            received += headers
            return next.startCall(call, headers)
        }
    }

    private val name = InProcessServerBuilder.generateName()

    private val server = InProcessServerBuilder.forName(name).directExecutor()
        .apply { services.forEach { addService(ServerInterceptors.intercept(it, capture)) } }
        .build()
        .start()

    val channel: ManagedChannel = InProcessChannelBuilder.forName(name).directExecutor()
        .intercept(TinvestChannels.authInterceptor("test-token", "test-app"))
        .build()

    override fun close() {
        channel.shutdownNow()
        server.shutdownNow()
    }
}
