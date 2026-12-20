package ru.enzolu.invest.domain.port

/** Read-only access to open sandbox accounts. It never creates or mutates a broker account. */
fun interface SandboxAccountReader {
    fun accounts(): List<BrokerAccount>
}
