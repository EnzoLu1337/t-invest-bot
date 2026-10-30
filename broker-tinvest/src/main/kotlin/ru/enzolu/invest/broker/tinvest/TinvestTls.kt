package ru.enzolu.invest.broker.tinvest

import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Trust for `*.tbank.ru`: JDK default anchors plus the bundled Russian Trusted Root CA (absent from JDK cacerts). */
internal object TinvestTls {

    private const val ROOT_CA = "/tinvest/russian-trusted-root-ca.pem"

    fun trustManagers(): Array<TrustManager> {
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        defaultTrustManager().acceptedIssuers.forEachIndexed { i, cert -> keyStore.setCertificateEntry("jdk-$i", cert) }
        val pem = requireNotNull(TinvestTls::class.java.getResourceAsStream(ROOT_CA)) { "Missing resource $ROOT_CA" }
        pem.use { stream ->
            CertificateFactory.getInstance("X.509").generateCertificates(stream)
                .forEachIndexed { i, cert -> keyStore.setCertificateEntry("russian-trusted-root-$i", cert) }
        }
        return trustManagerFactory().apply { init(keyStore) }.trustManagers
    }

    private fun defaultTrustManager(): X509TrustManager =
        trustManagerFactory().apply { init(null as KeyStore?) }.trustManagers.filterIsInstance<X509TrustManager>().first()

    private fun trustManagerFactory(): TrustManagerFactory =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
}
