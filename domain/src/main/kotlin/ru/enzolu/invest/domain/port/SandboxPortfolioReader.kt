package ru.enzolu.invest.domain.port

import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

/** Read-only access to the current portfolio of an imported sandbox account. */
fun interface SandboxPortfolioReader {
    fun portfolio(account: Account): PortfolioSnapshot
}
