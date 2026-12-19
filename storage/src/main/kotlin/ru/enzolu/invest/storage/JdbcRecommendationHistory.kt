package ru.enzolu.invest.storage

import java.sql.Types
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.InvestmentThesis
import ru.enzolu.invest.domain.digest.Recommendation
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.Stance
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.RecommendationHistory

/** The SENT transition publishes all rows atomically, including after recovery. */
@Repository
class JdbcRecommendationHistory(private val jdbc: JdbcClient) : RecommendationHistory {
    override fun latest(uids: Set<InstrumentUid>, through: LocalDate): List<Recommendation> {
        if (uids.isEmpty()) return emptyList()
        val current = linkedMapOf<InstrumentUid, Recommendation>()
        jdbc.sql("""
            select d.*, r.run_date from digest_recommendation d join digest_run r on r.id = d.run_id
            where d.instrument_uid in (:uids) and r.run_date <= :through
              and r.role = 'OFFICIAL' and r.status = 'SENT' and d.blocks = '[]'::jsonb
            order by r.run_date, d.instrument_uid
        """.trimIndent()).param("uids", uids.map { it.value }).param("through", through).query { rs, _ ->
            val uid = InstrumentUid(rs.getString("instrument_uid"))
            val day = rs.getObject("run_date", LocalDate::class.java)
            val runId = rs.getLong("run_id")
            val thesis = InvestmentThesis(Stance.valueOf(rs.getString("stance")), rs.getString("business_view"),
                rs.getString("valuation_view"), rs.getInt("horizon_days"))
            val draft = RecommendationDraft(uid, rs.getString("code"), Advice.valueOf(rs.getString("action")), thesis,
                rs.getObject("valid_until", LocalDate::class.java),
                Json.parseToJsonElement(rs.getString("evidence")).jsonArray.map { it.jsonPrimitive.content },
                rs.getString("reason"), rs.getString("counter_argument"), rs.getString("uncertainty"))
            val previous = current[uid]
            // Fact ids are local to an issue. A renumbering must not create another version.
            val same = previous != null && previous.draft.validUntil >= day &&
                previous.draft.copy(evidence = draft.evidence, code = draft.code) == draft
            val version = (previous?.version ?: 0) + if (previous?.draft?.thesis == thesis) 0 else 1
            current[uid] = Recommendation(draft, if (same) previous!!.createdRunId else runId, runId,
                if (same) previous!!.previousRunId else previous?.createdRunId, version, thesis.reviewBy(day))
        }.list()
        return current.values.filter { it.draft.action != Advice.CANCEL && it.draft.validUntil >= through }
    }
}

/** Called only inside the same locked transaction as the archive and message parts. */
internal fun stageRecommendations(jdbc: JdbcClient, runId: Long, archive: DigestArchive) {
    if (archive.recommendations.isEmpty()) return
    val known = archive.facts.facts.mapTo(hashSetOf()) { it.id }
    for (row in archive.recommendations) {
        require(row.blocks.isNotEmpty() || (row.evidence.all { it in known } && row.validUntil >= archive.facts.date))
        jdbc.sql("""
            insert into digest_recommendation (run_id, instrument_uid, code, action, stance, business_view,
                valuation_view, horizon_days, valid_until, evidence, reason, counter_argument, uncertainty, blocks)
            select id, :uid, :code, :action, :stance, :business, :valuation, :horizon, :until,
                cast(:evidence as jsonb), :reason, :counter, :uncertainty, cast(:blocks as jsonb)
            from digest_run where id = :id and role = 'OFFICIAL'
        """.trimIndent()).param("id", runId).param("uid", row.uid.value).param("code", row.code)
            .param("action", row.action.name).param("stance", row.thesis.stance.name)
            .param("business", row.thesis.businessView).param("valuation", row.thesis.valuationView, Types.VARCHAR)
            .param("horizon", row.thesis.horizonDays).param("until", row.validUntil)
            .param("evidence", Json.encodeToString(row.evidence)).param("reason", row.reason)
            .param("counter", row.counterArgument).param("uncertainty", row.uncertainty)
            .param("blocks", Json.encodeToString(row.blocks.sorted())).update()
    }
}
