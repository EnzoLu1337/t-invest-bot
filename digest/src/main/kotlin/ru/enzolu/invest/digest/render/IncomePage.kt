package ru.enzolu.invest.digest.render

enum class IncomePage {
    SUMMARY,
    SECURITIES,
    WINNERS,
    LOSERS,
    DIVIDENDS,
    COUPONS,
    EXPENSES,
    MONTHS,
    TAXES,
    FEES,
    DETAILS,
    DAYS,
    GAPS,
}

data class IncomeDetailButton(val label: String, val index: Int)

data class IncomeText(val html: String, val pages: Int = 1, val details: List<IncomeDetailButton> = emptyList()) {
    init { require(pages >= 1) }
}
