package ru.enzolu.invest.telegram.api

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.OkHttpClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import ru.enzolu.invest.telegram.Navigation
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.SendOutcome

class StrictTelegramDeliveryTest {
    private val servers = mutableListOf<HttpServer>()

    @AfterEach
    fun stopServers() {
        servers.forEach { it.stop(0) }
    }

    @Test
    fun `loopback endpoint rejects unsupported schemes`() {
        listOf("ftp", "file", "ws").forEach { scheme ->
            shouldThrow<IllegalArgumentException> {
                StrictTelegramDelivery("$scheme://127.0.0.1:1234", "test-token", 1001)
            }
        }
        StrictTelegramDelivery("http://127.0.0.1:1234", "test-token", 1001)
    }

    @Test
    fun `TLS disconnect before request can reconnect once with a single POST`() {
        val server = server { reply(it, 200, """{"ok":true,"result":{"message_id":321}}""") }
        val connects = AtomicInteger()
        val builder = OkHttpClient.Builder().addInterceptor { chain ->
            if (connects.incrementAndGet() == 1) throw disconnect()
            chain.proceed(chain.request())
        }
        val sender = StrictTelegramDelivery(server.url, "test-token", 1001, Duration.ofSeconds(2), builder)
        sender.send("html") shouldBe SendOutcome.Accepted(321)
        connects.get() shouldBe 2
        server.requests shouldBe 1
    }

    @Test
    fun `persistent preflight TLS loss is bounded and certificate failure is never retried`() {
        val server = server { error("must not send") }
        for ((failure, attempts) in listOf(
            disconnect() to 2,
            SSLHandshakeException("untrusted").apply { initCause(CertificateException()) } to 1,
        )) {
            val connects = AtomicInteger()
            val builder = OkHttpClient.Builder().addInterceptor {
                connects.incrementAndGet()
                throw failure
            }
            val sender = StrictTelegramDelivery(server.url, "test-token", 1001, Duration.ofSeconds(2), builder)
            sender.send("html") shouldBe SendOutcome.Unknown
            connects.get() shouldBe attempts
        }
        server.requests shouldBe 0
    }

    @Test
    fun `TLS loss after POST does not even attempt to reconnect`() {
        val server = server { reply(it, 200, """{"ok":true,"result":{"message_id":321}}""") }
        val connects = AtomicInteger()
        val builder = OkHttpClient.Builder().addInterceptor { chain ->
            connects.incrementAndGet()
            chain.proceed(chain.request()).close()
            throw disconnect()
        }
        val sender = StrictTelegramDelivery(server.url, "test-token", 1001, Duration.ofSeconds(2), builder)
        sender.send("html") shouldBe SendOutcome.Unknown
        connects.get() shouldBe 1
        server.requests shouldBe 1
    }

    private fun disconnect() = SSLHandshakeException("peer closed").apply { initCause(EOFException()) }

    @Test
    fun `unknown delivery reports only bounded transport data once`() {
        val diagnostics = mutableListOf<String>()
        fun checkFailure(builder: OkHttpClient.Builder, status: Int = 200) {
            val server = server { reply(it, status, "private response") }
            val delivery = StrictTelegramDelivery(server.url, "secret-token", 1001, Duration.ofSeconds(2), builder,
                diagnose = { reason, code, started -> diagnostics += "$reason/$code/$started" })
            delivery.send("private text") shouldBe SendOutcome.Unknown
        }
        checkFailure(OkHttpClient.Builder().addInterceptor { throw javax.net.ssl.SSLException("secret-token") })
        checkFailure(OkHttpClient.Builder())
        checkFailure(OkHttpClient.Builder(), 503)
        diagnostics shouldBe listOf("TLS/null/false", "INVALID_RESPONSE/200/true", "HTTP/503/true")
    }

    @Test
    fun `accepted response sends requested HTML once`() {
        val server = server { exchange -> reply(exchange, 200, """{"ok":true,"result":{"message_id":321}}""") }
        val delivery = delivery(server)
        val destination = delivery.destination

        delivery.send("<b>Дайджест</b>") shouldBe SendOutcome.Accepted(321)
        delivery.destination shouldBe destination
        server.requests shouldBe 1
        val request = Json.parseToJsonElement(server.bodies.single()).jsonObject
        request["chat_id"]?.jsonPrimitive?.content shouldBe "1001"
        request["text"]?.jsonPrimitive?.content shouldBe "<b>Дайджест</b>"
        request["parse_mode"]?.jsonPrimitive?.content shouldBe "HTML"
        request["link_preview_options"]?.jsonObject?.get("is_disabled")?.jsonPrimitive?.content shouldBe "true"
    }

    @Test
    fun `only the final strict POST includes currently available buttons and credentials still identify destination`() {
        val server = server { exchange -> reply(exchange, 200, """{"ok":true,"result":{"message_id":321}}""") }
        val delivery = StrictTelegramDelivery(server.url, "test-token", 1001,
            buttons = Navigation(digest = true, corporate = false).digestButtons())
        delivery.destination shouldBe delivery(server).destination
        delivery.send("first", false) shouldBe SendOutcome.Accepted(321)
        delivery.send("last", true) shouldBe SendOutcome.Accepted(321)
        server.requests shouldBe 2
        val (first, last) = server.bodies.map { Json.parseToJsonElement(it).jsonObject }
        first["reply_markup"] shouldBe null
        last["text"]!!.jsonPrimitive.content shouldBe "last"
        val rows = last["reply_markup"]!!.jsonObject["inline_keyboard"]!!.jsonArray
        rows.single().jsonArray.map { it.jsonObject["callback_data"]!!.jsonPrimitive.content } shouldBe
            listOf("n1:portfolio", "n1:market")
    }

    @Test
    fun `valid rate limit response carries positive retry delay`() {
        val server = server { exchange -> reply(exchange, 429, """{"ok":false,"error_code":429,"parameters":{"retry_after":3}}""") }

        delivery(server).send("html") shouldBe SendOutcome.RetryAfter(3)
        server.requests shouldBe 1
    }

    @Test
    fun `matching permanent client errors are terminal`() {
        listOf(400, 401, 403, 404).forEach { status ->
            val server = server { exchange -> reply(exchange, status, """{"ok":false,"error_code":$status}""") }
            delivery(server).send("html") shouldBe SendOutcome.Rejected
            server.requests shouldBe 1
        }
    }

    @Test
    fun `invalid JSON and non-integer retry delay are unknown`() {
        listOf(
            """{"ok":false,"error_code":429,"parameters":{"retry_after":0}}""",
            """{"ok":false,"error_code":429,"parameters":{"retry_after":3.5}}""",
            """{"ok":false,"error_code":401}""",
            """{"ok":true,"result":{"message_id":321}}""",
        ).forEach { body ->
            val server = server { exchange -> reply(exchange, 429, body) }
            delivery(server).send("html") shouldBe SendOutcome.Unknown
            server.requests shouldBe 1
        }
    }

    @Test
    fun `ambiguous envelopes are unknown after exactly one POST`() {
        val ambiguous = listOf(
            429 to """{"ok":true,"ok":false,"error_code":429,"parameters":{"retry_after":3}}""",
            429 to """{"ok":false,"error_code":429,"parameters":{"retry_after":1,"retry_after":3}}""",
            429 to """{"ok":false,"error_code":429,"parameters":{"retry_after":3},"other":[{"x":1,"x":2}]}""",
            429 to """{"ok":false,"error_code":429,"parameters":{"retry_after":3}} {}""",
            429 to """{"ok":false,"error_code":429,"parameters":{"retry_after":3}} garbage""",
            429 to """{"ok":false,"error_code":429,"parameters":{"retry_after":3},"result":{"message_id":321}}""",
            400 to """{"ok":false,"error_code":400,"result":{"message_id":321}}""",
            200 to """{"ok":true,"result":{"message_id":321},"error_code":400}""",
        )
        ambiguous.forEach { (status, body) ->
            val server = server { exchange -> reply(exchange, status, body) }
            delivery(server).send("html") shouldBe SendOutcome.Unknown
            server.requests shouldBe 1
        }
    }

    @Test
    fun `response cap counts decoded bytes not the gzip body`() {
        val json = """{"ok":true,"result":{"message_id":321}}"""
        listOf(65_536 to SendOutcome.Accepted(321), 65_537 to SendOutcome.Unknown).forEach { (size, expected) ->
            val body = ByteArrayOutputStream().use { buffer ->
                GZIPOutputStream(buffer).use { it.write(json.padEnd(size).toByteArray(StandardCharsets.UTF_8)) }
                buffer.toByteArray()
            }
            val server = server { exchange ->
                exchange.responseHeaders.add("Content-Encoding", "gzip")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }

            delivery(server).send("html") shouldBe expected
            server.requests shouldBe 1
        }
    }

    @Test
    fun `deadline returns unknown while DNS waits and never sends after DNS resumes`() {
        val server = server { exchange -> reply(exchange, 200, """{"ok":true,"result":{"message_id":321}}""") }
        val dns = BlockedDns(server)
        val delivery = StrictTelegramDelivery(server.url, "test-token", 1001, Duration.ofMillis(250), dns.builder)
        val send = FutureTask { delivery.send("html") to Thread.currentThread().isInterrupted }
        val caller = thread(isDaemon = true) { send.run() }
        try {
            dns.entered.await(2, TimeUnit.SECONDS) shouldBe true
            send.get(2, TimeUnit.SECONDS) shouldBe (SendOutcome.Unknown to false)
        } finally {
            dns.release.complete(Unit)
            caller.join(2000)
        }
        dns.finished.await(2, TimeUnit.SECONDS) shouldBe true
        dns.attempts.get() shouldBe 0
        server.requests shouldBe 0
    }

    @Test
    fun `caller interruption cancels blocked DNS wait without clearing interrupt flag`() {
        val server = server { exchange -> reply(exchange, 200, """{"ok":true,"result":{"message_id":321}}""") }
        val dns = BlockedDns(server)
        val delivery = StrictTelegramDelivery(server.url, "test-token", 1001, Duration.ofSeconds(5), dns.builder)
        val send = FutureTask { delivery.send("html") to Thread.currentThread().isInterrupted }
        val caller = thread(isDaemon = true) { send.run() }
        try {
            dns.entered.await(2, TimeUnit.SECONDS) shouldBe true
            caller.interrupt()
            send.get(2, TimeUnit.SECONDS) shouldBe (SendOutcome.Unknown to true)
        } finally {
            dns.release.complete(Unit)
            caller.join(2000)
        }
        dns.finished.await(2, TimeUnit.SECONDS) shouldBe true
        dns.attempts.get() shouldBe 0
        server.requests shouldBe 0
    }

    @Test
    fun `malformed rate limit is unknown`() {
        val server = server { exchange -> reply(exchange, 429, """{"ok":false,"error_code":429,"parameters":{"retry_after":"3"}}""") }

        delivery(server).send("html") shouldBe SendOutcome.Unknown
        server.requests shouldBe 1
    }

    @Test
    fun `2xx response without positive integer message id is unknown`() {
        listOf("""{"ok":true,"result":{"message_id":0}}""", """{"ok":true,"result":{"message_id":"321"}}""", """{"ok":true,"result":{"message_id":1.5}}""").forEach { body ->
            val server = server { exchange -> reply(exchange, 200, body) }
            delivery(server).send("html") shouldBe SendOutcome.Unknown
            server.requests shouldBe 1
        }
    }

    @Test
    fun `503 with retry after zero is unknown without automatic follow up`() {
        val server = server { exchange ->
            exchange.responseHeaders.add("Retry-After", "0")
            reply(exchange, 503, """{"ok":false,"error_code":503}""")
        }

        delivery(server).send("html") shouldBe SendOutcome.Unknown
        server.requests shouldBe 1
    }

    @Test
    fun `invalid retry header does not escape async dispatcher`() {
        val server = server { exchange ->
            exchange.responseHeaders.add("Retry-After", "999999999999")
            reply(exchange, 503, "unavailable")
        }
        val escaped = CompletableFuture<Boolean>()
        val executor = object : ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue(),
            { task -> Thread(task).apply { uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, _ -> } } },
        ) {
            override fun afterExecute(task: Runnable, failure: Throwable?) {
                escaped.complete(failure != null)
            }
        }
        try {
            val builder = OkHttpClient.Builder().dispatcher(Dispatcher(executor))
            val delivery = StrictTelegramDelivery(server.url, "test-token", 1001, Duration.ofSeconds(2), builder)

            delivery.send("html") shouldBe SendOutcome.Unknown
            server.requests shouldBe 1
            escaped.get(2, TimeUnit.SECONDS) shouldBe false
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `redirect is not followed`() {
        val server = server { exchange ->
            exchange.responseHeaders.add("Location", "/redirect-target")
            reply(exchange, 302, "redirect")
        }

        delivery(server).send("html") shouldBe SendOutcome.Unknown
        server.requests shouldBe 1
    }

    @Test
    fun `malformed JSON is unknown`() {
        val server = server { exchange -> reply(exchange, 200, "not-json") }

        delivery(server).send("html") shouldBe SendOutcome.Unknown
        server.requests shouldBe 1
    }

    @Test
    fun `socket close after request is unknown after one POST`() {
        val server = server { exchange -> exchange.close() }

        delivery(server).send("html") shouldBe SendOutcome.Unknown
        server.requests shouldBe 1
    }

    @Test
    fun `call timeout is unknown after one POST`() {
        val server = server { exchange ->
            Thread.sleep(500)
            runCatching { reply(exchange, 200, """{"ok":true,"result":{"message_id":321}}""") }
        }

        delivery(server, timeoutMillis = 100).send("html") shouldBe SendOutcome.Unknown
        server.requests shouldBe 1
    }

    @Test
    fun `destination changes with credentials or endpoint without exposing routing values`() {
        val server = server { exchange -> reply(exchange, 200, """{"ok":true,"result":{"message_id":321}}""") }
        val base = server.url
        val actual = StrictTelegramDelivery(base, "secret-token", 1001)

        actual.destination shouldBe delivery(server, token = "secret-token").destination
        actual.destination shouldNotContain "secret-token"
        actual.destination shouldNotContain "1001"
        StrictTelegramDelivery(base, "other-token", 1001).destination shouldNotBe actual.destination
        StrictTelegramDelivery(base, "secret-token", 1002).destination shouldNotBe actual.destination
        StrictTelegramDelivery("$base/other", "secret-token", 1001).destination shouldNotBe actual.destination
    }

    private fun delivery(server: LocalServer, token: String = "test-token", timeoutMillis: Long = 2_000) =
        StrictTelegramDelivery(server.url, token, 1001, java.time.Duration.ofMillis(timeoutMillis))

    private fun server(handler: (HttpExchange) -> Unit): LocalServer {
        val captured = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool { task -> Thread(task, "strict-delivery-test").apply { isDaemon = true } }
        server.createContext("/") { exchange ->
            captured += exchange.requestBody.readAllBytes().toString(StandardCharsets.UTF_8)
            handler(exchange)
        }
        server.start()
        servers += server
        return LocalServer("http://127.0.0.1:${server.address.port}", captured)
    }

    private fun reply(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    // A synthetic proxy hostname forces DNS even though the request and its only possible route are loopback.
    private class BlockedDns(server: LocalServer) {
        val entered = CountDownLatch(1)
        val release = CompletableFuture<Unit>()
        val finished = CountDownLatch(1)
        val attempts = AtomicInteger()
        val builder = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("blocked.invalid", java.net.URI(server.url).port)))
            .dns { name ->
                check(name == "blocked.invalid")
                entered.countDown()
                release.join()
                listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
            }
            .eventListener(object : EventListener() {
                override fun requestHeadersStart(call: Call) { attempts.incrementAndGet() }
                override fun callEnd(call: Call) { finished.countDown() }
                override fun callFailed(call: Call, ioe: java.io.IOException) { finished.countDown() }
            })
    }

    private data class LocalServer(val url: String, val bodies: List<String>) {
        val requests: Int get() = bodies.size
    }
}
