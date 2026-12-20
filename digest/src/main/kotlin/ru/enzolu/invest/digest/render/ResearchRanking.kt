package ru.enzolu.invest.digest.render

import java.time.LocalDate
import ru.enzolu.invest.domain.port.BondCandidate
import ru.enzolu.invest.domain.port.FundCandidate
import ru.enzolu.invest.digest.analysis.ResearchEvent
import ru.enzolu.invest.domain.port.ScreenCandidate
import ru.enzolu.invest.digest.analysis.Topic
import ru.enzolu.invest.domain.instrument.InstrumentUid

enum class CandidateCategory(val label: String) {
    SHARE("акции"), BOND("облигации"), FUND("фонды"),
}

/** A candidate already saved by a local weekly screen. No network result is implied. */
data class ResearchCandidate(
    val uid: InstrumentUid,
    val ticker: String,
    val category: CandidateCategory,
    val score: Int,
    val date: LocalDate,
    val status: String,
    val fingerprint: String = "",
)

internal data class CandidateState(val score: Int, val fingerprint: String)

/** Stable local representation of selection evidence. It never leaves the application. */
internal object CandidateFingerprint {
    fun share(candidate: ScreenCandidate): String = canonical(
        "share", candidate.ticker, candidate.isin, candidate.sector, candidate.issuer,
        candidate.qualifiedOnly.toString(), candidate.pe.toPlainString(), candidate.median.toPlainString(),
        candidate.turnover.toPlainString(), candidate.drawdown?.toPlainString(), candidate.reasons.sorted().joinToString(","),
    )

    fun bond(candidate: BondCandidate): String = canonical(
        "bond", candidate.ticker, candidate.isin, candidate.sector, candidate.issuer,
        candidate.qualifiedOnly.toString(), candidate.forIis.toString(), candidate.board, candidate.maturity.toString(),
        candidate.yieldPercent.toPlainString(), candidate.durationDays.toString(), candidate.benchmark.toPlainString(),
        candidate.turnover.toPlainString(), candidate.rating, candidate.fitsHorizon.toString(), candidate.liquid.toString(),
    )

    fun fund(candidate: FundCandidate): String {
        val listing = candidate.listing
        return canonical(
            "fund", listing.ticker, listing.isin, listing.name, listing.sector, listing.focus,
            listing.qualifiedOnly.toString(), listing.forIis.toString(), listing.fee?.toPlainString(),
            candidate.turnover.toPlainString(), candidate.liquid.toString(), candidate.lowerFee.toString(),
        )
    }

    private fun canonical(vararg values: String?): String = values.joinToString(separator = "") {
        val value = it ?: "<null>"
        "${value.length}:$value;"
    }
}

internal enum class ResearchRankKind { EVENT, CANDIDATE }

internal data class ResearchRankEntry(
    val kind: ResearchRankKind,
    val identity: String,
    val label: String,
    val score: Int,
    val date: LocalDate,
    val detail: String,
)

internal fun rankResearch(
    events: List<ResearchEvent>,
    candidates: List<ResearchCandidate>,
    limit: Int = Int.MAX_VALUE,
): List<ResearchRankEntry> {
    require(limit >= 0)
    val eventRows = events.map { event ->
        ResearchRankEntry(
            ResearchRankKind.EVENT,
            "event:${event.uid?.value ?: "market"}:${event.topic}:${event.date}:${event.ticker}",
            event.ticker,
            event.score,
            event.date,
            event.topic.label,
        )
    }
    val candidateRows = candidates.map { candidate ->
        ResearchRankEntry(
            ResearchRankKind.CANDIDATE,
            "candidate:${candidate.uid.value}",
            candidate.ticker,
            candidate.score,
            candidate.date,
            "${candidate.category.label} · ${candidate.status}",
        )
    }
    return (eventRows + candidateRows)
        .distinctBy { it.identity }
        .sortedWith(
            compareBy<ResearchRankEntry> { it.kind.ordinal }
                .thenByDescending { it.score }
                .thenBy { it.date }
                .thenBy { it.label.uppercase() }
                .thenBy { it.detail }
                .thenBy { it.identity },
        )
        .take(limit)
}

private val Topic.label: String
    get() = when (this) {
        Topic.POLICY_BREACH -> "нарушение политики"
        Topic.DRAWDOWN -> "просадка"
        Topic.WITHDRAWAL -> "отзыв рейтинга"
        Topic.DOWNGRADE -> "снижение рейтинга"
        Topic.KEY_RATE -> "ключевая ставка"
        Topic.MOVE -> "движение цены"
        Topic.UPGRADE -> "повышение рейтинга"
        Topic.DIVIDEND -> "дивиденды"
        Topic.REPORT -> "отчётность"
        Topic.FUNDAMENTALS -> "финансовые показатели"
        Topic.OFFER -> "оферта"
        Topic.MATURITY -> "погашение"
        Topic.AMORTIZATION -> "амортизация"
        Topic.USD -> "USD/RUB"
        Topic.EUR -> "EUR/RUB"
        Topic.CNY -> "CNY/RUB"
        Topic.IMOEX -> "IMOEX"
        Topic.RGBI -> "RGBI"
        Topic.COMMODITY -> "сырьё"
        Topic.ROTATION -> "ротация заголовков"
    }

internal fun renderResearchRanking(
    events: List<ResearchEvent>,
    candidates: List<ResearchCandidate>,
    limit: Int = 5,
): String {
    val rows = rankResearch(events, candidates, limit)
    if (rows.isEmpty()) return ""
    return buildString {
        append("<b>Приоритеты исследования</b>")
        rows.forEachIndexed { index, row ->
            append("\n${index + 1}. ${safeText(row.label)} · ${RuFormat.date(row.date)} · балл ${row.score} · ")
            append(if (row.kind == ResearchRankKind.EVENT) "событие · " else "кандидат · ")
            append(safeText(row.detail))
        }
    }
}
