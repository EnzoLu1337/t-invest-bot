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
    val change: String = "",
    /** Bounded structured screen fields for the review card. */
    val attributes: Map<String, String> = emptyMap(),
)

internal data class CandidateState(
    val score: Int,
    val fingerprint: String,
    val identity: String = "",
    val reasons: String = "",
    val policy: String = "",
)

/** Stable local representation of selection evidence. It never leaves the application. */
internal object CandidateFingerprint {
    data class Parts(val identity: String, val reasons: String, val policy: String) {
        val full: String get() = canonical("identity", identity, "reasons", reasons, "policy", policy)
    }

    fun shareParts(candidate: ScreenCandidate): Parts = Parts(
        canonical("share", candidate.ticker, candidate.isin, candidate.sector, candidate.issuer),
        canonical(candidate.pe.toPlainString(), candidate.median.toPlainString(), candidate.turnover.toPlainString(),
            candidate.drawdown?.toPlainString(), candidate.dividendYield?.toPlainString(), candidate.reasons.sorted().joinToString(",")),
        canonical(candidate.qualifiedOnly.toString()),
    )

    fun share(candidate: ScreenCandidate): String = shareParts(candidate).full

    fun bondParts(candidate: BondCandidate): Parts = Parts(
        canonical("bond", candidate.ticker, candidate.isin, candidate.sector, candidate.issuer,
            candidate.board, candidate.maturity.toString()),
        canonical(candidate.yieldPercent.toPlainString(), candidate.durationDays.toString(), candidate.benchmark.toPlainString(),
            candidate.turnover.toPlainString()),
        canonical(candidate.qualifiedOnly.toString(), candidate.forIis.toString(), candidate.rating,
            candidate.fitsHorizon.toString(), candidate.liquid.toString()),
    )

    fun bond(candidate: BondCandidate): String = bondParts(candidate).full

    fun fundParts(candidate: FundCandidate): Parts {
        val listing = candidate.listing
        return Parts(
            canonical("fund", listing.ticker, listing.isin, listing.name, listing.sector, listing.focus),
            canonical(listing.fee?.toPlainString(), candidate.turnover.toPlainString(), candidate.lowerFee.toString()),
            canonical(listing.qualifiedOnly.toString(), listing.forIis.toString(), candidate.liquid.toString()),
        )
    }

    fun fund(candidate: FundCandidate): String = fundParts(candidate).full

    private fun canonical(vararg values: String?): String = values.joinToString(separator = "") {
        val value = it ?: "<null>"
        "${value.length}:$value;"
    }
}

internal fun candidateState(score: Int, parts: CandidateFingerprint.Parts): CandidateState =
    CandidateState(score, parts.full, parts.identity, parts.reasons, parts.policy)

internal fun candidateChanges(previous: CandidateState?, current: CandidateState): String {
    if (previous == null || previous.fingerprint.isEmpty()) return ""
    if (previous.identity.isEmpty() || previous.reasons.isEmpty() || previous.policy.isEmpty()) return ""
    return buildList {
        if (previous.identity != current.identity) add("identity")
        if (previous.reasons != current.reasons) add("reasons")
        if (previous.policy != current.policy) add("policy")
        if (isEmpty() && previous.score != current.score) add("score")
    }.joinToString(",")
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
            buildString {
                append(candidate.category.label).append(" · ").append(candidate.status)
                if (candidate.change.isNotBlank()) append(" · изменения: ").append(candidate.change)
            },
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
