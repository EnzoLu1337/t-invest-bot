package ru.enzolu.invest.broker.tinvest

import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import java.security.MessageDigest
import java.util.HexFormat
import javax.net.ssl.X509TrustManager
import org.junit.jupiter.api.Test

class TinvestTlsTest {

    private val issuers = TinvestTls.trustManagers().filterIsInstance<X509TrustManager>().single().acceptedIssuers.toList()

    @Test
    fun `trusts the Russian Trusted Root CA with the published fingerprint`() {
        val root = issuers.first { it.subjectX500Principal.name.contains("CN=Russian Trusted Root CA") }

        HexFormat.ofDelimiter(":").withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(root.encoded)) shouldBe
            "D2:6D:2D:02:31:B7:C3:9F:92:CC:73:85:12:BA:54:10:35:19:E4:40:5D:68:B5:BD:70:3E:97:88:CA:8E:CF:31"
    }

    @Test
    fun `keeps the JDK default trust anchors`() {
        issuers.size shouldBeGreaterThan 50
    }
}
