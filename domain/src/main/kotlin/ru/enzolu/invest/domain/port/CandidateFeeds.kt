package ru.enzolu.invest.domain.port

import java.time.Instant
import ru.enzolu.invest.domain.instrument.InstrumentUid

/** No request parameters. Candidate matching happens only after the public catalogue is loaded. */
fun interface PublicShareFigures {
    fun publicFigures(): List<CompanyFigures>
}

data class CompanyFigures(val uid: InstrumentUid, val ticker: String, val isin: String, val figures: AssetFigures)
data class WeeklyFigures(val checkedAt: Instant, val rows: List<CompanyFigures>)
data class DailyHeadlines(val checkedAt: Instant, val page: NewsPage)

enum class ArticleSource { ISS, WEBSITE }

data class CandidateExcerpt(val id: Int, val source: ArticleSource, val publication: Publication)

interface CandidateFeeds {
    fun save(excerpt: CandidateExcerpt): Boolean
    fun excerpts(at: Instant): List<CandidateExcerpt>
    fun save(news: DailyHeadlines): Boolean
    fun save(companies: WeeklyFigures): Boolean
    fun news(at: Instant): DailyHeadlines?
    fun figures(at: Instant): WeeklyFigures?
}
