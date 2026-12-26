package ru.enzolu.invest.storage

import java.sql.Types
import ru.enzolu.invest.domain.port.RecommendationKey
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.InvestmentThesis
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.ReviewKind
import ru.enzolu.invest.domain.digest.Stance
import ru.enzolu.invest.domain.port.DigestObservation
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.ObservationHistory
import ru.enzolu.invest.storage.json.DigestArchiveJson
import ru.enzolu.invest.storage.json.TradeTermsJson

@Repository
class JdbcObservationHistory(private val jdbc: JdbcClient) : ObservationHistory {
    override fun forRecommendation(key: RecommendationKey): DigestObservation? =
        jdbc.sql("""
            select r.run_date, r.archive, r.role, d.*
            from digest_recommendation d join digest_run r on r.id = d.run_id
            where d.run_id = :run and d.instrument_uid = :uid
              and r.role in ('OFFICIAL', 'REVIEW') and r.status = 'SENT' and r.archive is not null
        """.trimIndent()).param("run", key.runId).param("uid", key.uid.value).query { row, _ ->
            val draft = readRecommendation(row)
            if (draft.evidence.isEmpty()) null else runCatching {
                DigestArchiveJson.recommendationEvidence(
                    row.getString("archive"), row.getObject("run_date", LocalDate::class.java), draft,
                    reviewRunId = key.runId.takeIf { row.getString("role") == "REVIEW" },
                )
            }.getOrNull()
        }.list().singleOrNull()

    override fun find(number: Int, date: LocalDate?): DigestObservation? {
        if (number !in 1..6) return null
        if (number >= 4) return jdbc.sql("""
            with issue as (
                select id, run_date, archive from digest_run
                where role = 'OFFICIAL' and status = 'SENT'
                  and (cast(:day as date) is null or run_date = :day)
                order by run_date desc limit 1
            )
            select i.run_date, i.archive, d.*, review.kind as review_kind,
                review.reason as review_reason, review.evidence as review_evidence,
                review.previous_recommendation
            from issue i join digest_recommendation d on i.id = d.run_id
            left join lateral (
                select v.kind, v.reason, v.evidence, to_jsonb(old) as previous_recommendation
                from digest_trade_review v
                join digest_recommendation old on old.run_id = v.issued_run_id
                    and old.instrument_uid = v.instrument_uid
                where v.run_id = i.id and v.instrument_uid = d.instrument_uid
                order by v.issued_run_id desc
                limit 1
            ) review on true
            where d.blocks = '[]'::jsonb and d.trade_terms ->> 'ordinal' = :number
        """.trimIndent()).param("day", date, Types.DATE).param("number", number.toString()).query { row, _ ->
            val reviewKind = row.getString("review_kind")?.let(ReviewKind::valueOf)
            val reviewReason = row.getString("review_reason")?.let { reason ->
                EvidenceStatement(reason, Json.parseToJsonElement(row.getString("review_evidence")).jsonArray
                    .map { it.jsonPrimitive.content })
            }
            val previous = row.getString("previous_recommendation")?.let(::readRecommendationJson)
            DigestArchiveJson.trade(row.getString("archive"), row.getObject("run_date", LocalDate::class.java),
                readRecommendation(row), previous, reviewKind, reviewReason)
        }.list().singleOrNull()
        // Legacy archives have run-local refs only. Never infer identity from their tickers.
        return jdbc.sql("""
            with issue as (
                select id, run_date, archive from digest_run
                where role = 'OFFICIAL' and status = 'SENT'
                  and (cast(:day as date) is null or run_date = :day)
                order by run_date desc limit 1
            )
            select i.run_date, i.archive, (
                select max(r.run_date) from digest_observation h join digest_run r on r.id = h.run_id
                where h.instrument_uid = o.instrument_uid and r.run_date < i.run_date
                  and r.role = 'OFFICIAL' and r.status = 'SENT'
            ) as previous_date
            from issue i left join digest_observation o on o.run_id = i.id and o.ordinal = :number
        """.trimIndent()).param("day", date, Types.DATE).param("number", number).query { row, _ ->
            DigestArchiveJson.observation(row.getString("archive"), number, row.getObject("run_date", LocalDate::class.java),
                row.getObject("previous_date", LocalDate::class.java))
        }.list().singleOrNull()
    }

    private fun readRecommendationJson(value: String): RecommendationDraft {
        val row = Json.parseToJsonElement(value).jsonObject
        fun text(key: String) = row.getValue(key).jsonPrimitive.content
        val thesis = InvestmentThesis(
            Stance.valueOf(text("stance")), text("business_view"),
            row["valuation_view"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull,
            text("horizon_days").toInt(),
        )
        return RecommendationDraft(
            InstrumentUid(text("instrument_uid")), text("code"), Advice.valueOf(text("action")), thesis,
            LocalDate.parse(text("valid_until")), row.getValue("evidence").jsonArray.map { it.jsonPrimitive.content },
            text("reason"), text("counter_argument"), text("uncertainty"),
            trade = row["trade_terms"]?.takeUnless { it is JsonNull }?.let { TradeTermsJson.decode(it.toString()) },
        )
    }
}
