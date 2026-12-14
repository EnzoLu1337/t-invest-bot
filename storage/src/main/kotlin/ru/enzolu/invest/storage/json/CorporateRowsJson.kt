package ru.enzolu.invest.storage.json

import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.CorporateRow
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.ReportRow
import ru.enzolu.invest.domain.market.canonical
import ru.enzolu.invest.domain.money.Money

/** Batch payload. Check supplies kind and UID; source instants retain full precision. */
internal object CorporateRowsJson {
    fun encode(rows: List<CorporateRow>): String = rows.asSequence().map { row ->
        when (row) {
            is DividendRow -> Json.encodeToString(Dividend(
                row.at.toString(), row.amount?.canonicalJson(), row.lastBuy?.toString(), row.payment?.toString(),
                row.declared?.toString(), row.type, row.close?.canonicalJson(), row.createdAt?.toString(),
            ))
            is ReportRow -> Json.encodeToString(Report(row.at.toString(), row.year, row.number, row.period, row.createdAt?.toString()))
        }
    }.distinct().sorted().joinToString(separator = ",", prefix = "[", postfix = "]")

    fun decode(kind: CorporateKind, payload: String): List<CorporateRow> = when (kind) {
        CorporateKind.DIVIDEND -> decodeDividends(payload)
        CorporateKind.REPORT -> Json.decodeFromString<List<Report>>(payload).map {
            ReportRow(Instant.parse(it.at), it.year, it.number, it.period, it.createdAt?.let(Instant::parse))
        }
    }

    fun decodeDividends(payload: String): List<DividendRow> = Json.decodeFromString<List<Dividend>>(payload).map {
        DividendRow(
            Instant.parse(it.at), it.amount?.toDomain(), it.lastBuy?.let(Instant::parse), it.payment?.let(Instant::parse),
            it.declared?.let(Instant::parse), it.type, it.close?.toDomain(), it.createdAt?.let(Instant::parse),
        )
    }

    private fun Money.canonicalJson() = MoneyJson(amount.canonical().toPlainString(), currency.code)

    @Serializable
    private data class Dividend(
        val at: String,
        val amount: MoneyJson?,
        val lastBuy: String?,
        val payment: String?,
        val declared: String?,
        val type: String,
        val close: MoneyJson?,
        val createdAt: String?,
    )

    @Serializable
    private data class Report(val at: String, val year: Int, val number: Int, val period: String, val createdAt: String?)
}
