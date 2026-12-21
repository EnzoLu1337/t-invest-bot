package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.enzolu.invest.storage.PostgresTestcontainer

/** Opt-in subprocess smoke: RUN_BOOT_JAR_SMOKE=true after :app:bootJar. */
class BootJarSmokeTest {
    @Test
    fun `Gradle test worker strips inherited Spring application JSON`() {
        System.getenv().containsKey("SPRING_APPLICATION_JSON") shouldBe false
    }

    @Test
    fun `child configuration does not inherit production environment overrides`() {
        val process = ProcessBuilder()
        process.environment().apply {
            clear()
            putAll(mapOf(
                "SPRING_DATASOURCE_URL" to "jdbc:postgresql://127.0.0.1:1/production",
                "SPRING_LIQUIBASE_URL" to "jdbc:postgresql://127.0.0.1:1/production",
                "SPRING_APPLICATION_JSON" to "{}",
                "SPRING_PROFILES_ACTIVE" to "production",
                "SPRING_CONFIG_LOCATION" to "file:/not-used/",
                "JDK_JAVA_OPTIONS" to "-Dserver.address=0.0.0.0",
                "INVEST_TELEGRAM_ENABLED" to "true",
                "TELEGRAM_BOT_TOKEN" to "not-used",
                "CORPORATE_EVENTS_ENABLED" to "true",
                "INVEST_CORPORATE_EVENTS_ENABLED" to "true",
                "INVEST_CORPORATEEVENTS_ENABLED" to "true",
                "DB_URL" to "jdbc:postgresql://127.0.0.1:1/production",
            ))
        }

        process.configureEnvironment("jdbc:postgresql://127.0.0.1:43210/smoke", "smoke-user", "smoke-password")

        process.environment() shouldBe mapOf(
            "DB_URL" to "jdbc:postgresql://127.0.0.1:43210/smoke",
            "DB_USER" to "smoke-user",
            "DB_PASSWORD" to "smoke-password",
            "TINVEST_TOKEN" to "test-token",
            "TELEGRAM_ENABLED" to "false",
            "CORPORATE_EVENTS_ENABLED" to "false",
            "DIGEST_AUTOMATIC_ENABLED" to "false",
            "DIGEST_OMNIROUTE_ENABLED" to "false",
        )
    }

    private fun ProcessBuilder.configureEnvironment(url: String, username: String, password: String) {
        environment().apply {
            clear()
            put("DB_URL", url)
            put("DB_USER", username)
            put("DB_PASSWORD", password)
            put("TINVEST_TOKEN", "test-token")
            put("TELEGRAM_ENABLED", "false")
            put("CORPORATE_EVENTS_ENABLED", "false")
            put("DIGEST_AUTOMATIC_ENABLED", "false")
            put("DIGEST_OMNIROUTE_ENABLED", "false")
        }
    }

    @Test
    fun `boot jar starts on loopback and runs migrations only on disposable postgres`(@TempDir directory: Path) {
        assumeTrue(System.getenv("RUN_BOOT_JAR_SMOKE") == "true", "opt in with RUN_BOOT_JAR_SMOKE=true")
        val jar = Path.of("build/libs/app.jar").toAbsolutePath()
        check(jar.toFile().isFile) { "Build app boot jar before running smoke test" }
        PostgresTestcontainer().postgres().use { postgres ->
            postgres.start()
            val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
            val process = ProcessBuilder(
                java, "-jar", jar.toString(),
                "--invest.market.sync-on-startup=false",
                "--invest.schedule.collection-cron=-",
                "--server.address=127.0.0.1",
                "--server.port=0",
                // Boot suppresses the connector's address-bearing log at its default log level.
                "--logging.level.org.apache.coyote.http11.Http11NioProtocol=INFO",
            ).redirectErrorStream(true).directory(directory.toFile()).apply {
                configureEnvironment(postgres.jdbcUrl, postgres.username, postgres.password)
            }.start()
            assertHealthyOnLoopback(process)
            postgres.createConnection("").use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("select to_regclass('public.digest_run') is not null").use { rows ->
                        rows.next() shouldBe true
                        rows.getBoolean(1) shouldBe true
                    }
                }
            }
        }
    }

    private fun assertHealthyOnLoopback(process: Process) {
        val port = AtomicInteger()
        val protocol = AtomicReference<String>()
        val started = CountDownLatch(1)
        val reader = Thread({
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    TOMCAT_PROTOCOL.find(line)?.let { protocol.set(it.groupValues[1]) }
                    val match = TOMCAT_PORT.find(line)
                    if (match != null) {
                        port.set(match.groupValues[1].toInt())
                        started.countDown()
                    }
                }
            }
            started.countDown()
        }, "boot-jar-smoke-log-reader").apply {
            isDaemon = true
            start()
        }
        try {
            started.await(60, TimeUnit.SECONDS) shouldBe true
            check(port.get() > 0) { "Boot jar exited before reporting an HTTP port" }
            val connector = protocol.get()
            check(connector?.startsWith("http-nio-127.0.0.1-") == true) { "Unexpected Tomcat protocol: $connector" }
            val client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(1)).build()
            val request = HttpRequest.newBuilder(URI("http://127.0.0.1:${port.get()}/actuator/health"))
                .timeout(Duration.ofSeconds(2)).GET().build()
            repeat(30) {
                val response = try {
                    client.send(request, HttpResponse.BodyHandlers.ofString())
                } catch (_: IOException) {
                    null
                }
                if (response?.statusCode() == 200 && response.body().contains("\"status\":\"UP\"")) {
                    val readiness = HttpRequest.newBuilder(URI("http://127.0.0.1:${port.get()}/actuator/health/readiness"))
                        .timeout(Duration.ofSeconds(2)).GET().build()
                    val readinessResponse = try {
                        client.send(readiness, HttpResponse.BodyHandlers.ofString())
                    } catch (_: IOException) {
                        null
                    }
                    if (readinessResponse?.statusCode() == 200 && readinessResponse.body().contains("\"status\":\"UP\"")) {
                        runReleaseSmoke(port.get())
                        return
                    }
                }
                Thread.sleep(200)
            }
            error("Boot jar health did not become UP")
        } finally {
            process.destroy()
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                process.waitFor(10, TimeUnit.SECONDS)
            }
            reader.join(1000)
        }
    }

    private fun runReleaseSmoke(port: Int) {
        val script = Path.of("../scripts/release-smoke.sh").toAbsolutePath()
        check(script.toFile().isFile) { "Release smoke script is missing: $script" }
        val smoke = ProcessBuilder("bash", script.toString()).apply {
            environment()["RELEASE_BASE_URL"] = "http://127.0.0.1:$port"
            redirectErrorStream(true)
        }.start()
        if (!smoke.waitFor(15, TimeUnit.SECONDS)) {
            smoke.destroyForcibly()
            error("Release smoke timed out")
        }
        check(smoke.exitValue() == 0) {
            "Release smoke failed: ${smoke.inputStream.bufferedReader().readText()}"
        }
    }

    private companion object {
        val TOMCAT_PORT = Regex("Tomcat started on port ([0-9]+) \\(http\\)")
        val TOMCAT_PROTOCOL = Regex("Starting ProtocolHandler \\[\"([^\"]+)\"]")
    }
}
