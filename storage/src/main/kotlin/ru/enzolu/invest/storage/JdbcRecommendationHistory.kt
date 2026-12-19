package ru.enzolu.invest.storage

import java.sql.Types
import ru.enzolu.invest.storage.json.TradeTermsJson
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
    override fun unsettled(through: LocalDate): List<Recommendation> {
        val uids = jdbc.sql("""
            select distinct d.instrument_uid from digest_recommendation d join digest_run r on r.id = d.run_id
            where d.trade_terms is not null and r.run_date <= :through and r.role = 'OFFICIAL' and r.status = 'SENT'
              and not exists (select 1 from digest_trade_close c join digest_run f on f.id = c.run_id
                  where c.issued_run_id = d.run_id and c.instrument_uid = d.instrument_uid
                  and f.run_date <= :through and f.role = 'OFFICIAL' and f.status = 'SENT')
        """.trimIndent()).param("through", through).query { row, _ -> InstrumentUid(row.getString(1)) }.list().toSet()
        return read(uids, through).filter { it.draft.trade != null }
    }

    override fun latest(uids: Set<InstrumentUid>, through: LocalDate): List<Recommendation> =
        read(uids, through).filter { it.draft.action != Advice.CANCEL && it.draft.validUntil >= through }

    private fun read(uids: Set<InstrumentUid>, through: LocalDate): List<Recommendation> {
        if (uids.isEmpty()) return emptyList()
        val current = linkedMapOf<InstrumentUid, Recommendation>()
        jdbc.sql("""
            select d.*, r.run_date, r.finished_at,
                (select min(t.confirmed_at) from digest_trade_trigger t join digest_run f on f.id = t.run_id
                    where t.issued_run_id = d.run_id and t.instrument_uid = d.instrument_uid
                    and f.run_date <= :through and f.role = 'OFFICIAL' and f.status = 'SENT') as triggered_at,
                exists (select 1 from digest_trade_close c join digest_run f on f.id = c.run_id
                    where c.issued_run_id = d.run_id and c.instrument_uid = d.instrument_uid
                    and f.run_date <= :through and f.role = 'OFFICIAL' and f.status = 'SENT') as closed
            from digest_recommendation d join digest_run r on r.id = d.run_id
            where d.instrument_uid in (:uids) and r.run_date <= :through
              and r.role = 'OFFICIAL' and r.status = 'SENT' and d.blocks = '[]'::jsonb
            order by r.run_date, d.instrument_uid
        """.trimIndent()).param("uids", uids.map { it.value }).param("through", through).query { rs, _ ->
            val uid = InstrumentUid(rs.getString("instrument_uid"))
            if (rs.getBoolean("closed")) {
                current.remove(uid)
                return@query Unit
            }
            val day = rs.getObject("run_date", LocalDate::class.java)
            val runId = rs.getLong("run_id")
            val draft = readRecommendation(rs)
            val thesis = draft.thesis
            val previous = current[uid]
            // Fact ids are local to an issue. A renumbering must not create another version.
            val same = previous != null && previous.draft.validUntil >= day &&
                previous.draft.copy(evidence = draft.evidence, code = draft.code) == draft
            val version = (previous?.version ?: 0) + if (previous?.draft?.thesis == thesis) 0 else 1
            current[uid] = Recommendation(draft, if (same) previous!!.createdRunId else runId, runId,
                if (same) previous!!.previousRunId else previous?.createdRunId, version, thesis.reviewBy(day),
                rs.getTimestamp("finished_at").toInstant().takeIf { draft.trade != null },
                rs.getTimestamp("triggered_at")?.toInstant())
        }.list()
        return current.values.toList()
    }
}

/** Called only inside the same locked transaction as the archive and message parts. */
internal fun stageRecommendations(jdbc: JdbcClient, runId: Long, archive: DigestArchive) {
    for (trigger in archive.tradeTriggers) {
        jdbc.sql("""
            insert into digest_trade_trigger (run_id, issued_run_id, instrument_uid, confirmed_at)
            select r.id, d.run_id, d.instrument_uid, :at
            from digest_run r join digest_recommendation d on d.run_id = :issued and d.instrument_uid = :uid
            join digest_run i on i.id = d.run_id
            where r.id = :id and r.role = 'OFFICIAL' and d.trade_terms -> 'levels' ->> 'min' is not null
              and i.role = 'OFFICIAL' and i.status = 'SENT' and i.run_date < r.run_date
              and i.finished_at < :at
        """.trimIndent()).param("id", runId).param("issued", trigger.issuedRunId).param("uid", trigger.uid.value)
            .param("at", java.sql.Timestamp.from(trigger.at)).update()
    }
    for (event in archive.tradeCloses) {
        jdbc.sql("""
            insert into digest_trade_close (run_id, issued_run_id, instrument_uid, closed_at, quantity, average_rub, reason)
            select r.id, d.run_id, d.instrument_uid, :at, :quantity, :average, :reason
            from digest_run r join digest_recommendation d on d.run_id = :issued and d.instrument_uid = :uid
            join digest_run i on i.id = d.run_id
            where r.id = :id and r.role = 'OFFICIAL' and d.trade_terms is not null
              and i.role = 'OFFICIAL' and i.status = 'SENT' and i.run_date < r.run_date
        """.trimIndent()).param("id", runId).param("issued", event.issuedRunId).param("uid", event.uid.value)
            .param("at", java.sql.Timestamp.from(event.at)).param("quantity", event.quantity, Types.NUMERIC)
            .param("average", event.averageRub, Types.NUMERIC).param("reason", event.reason.name).update()
    }
    if (archive.recommendations.isEmpty()) return
    val known = archive.facts.facts.mapTo(hashSetOf()) { it.id }
    for (row in archive.recommendations) {
        require(row.blocks.isNotEmpty() || (row.evidence.all { it in known } && row.validUntil >= archive.facts.date))
        jdbc.sql("""
            insert into digest_recommendation (run_id, instrument_uid, code, action, stance, business_view,
                valuation_view, horizon_days, valid_until, evidence, reason, counter_argument, uncertainty, blocks, trade_terms)
            select id, :uid, :code, :action, :stance, :business, :valuation, :horizon, :until,
                cast(:evidence as jsonb), :reason, :counter, :uncertainty, cast(:blocks as jsonb), cast(:terms as jsonb)
            from digest_run where id = :id and role = 'OFFICIAL'
        """.trimIndent()).param("id", runId).param("uid", row.uid.value).param("code", row.code)
            .param("action", row.action.name).param("stance", row.thesis.stance.name)
            .param("business", row.thesis.businessView).param("valuation", row.thesis.valuationView, Types.VARCHAR)
            .param("horizon", row.thesis.horizonDays).param("until", row.validUntil)
            .param("evidence", Json.encodeToString(row.evidence)).param("reason", row.reason)
            .param("counter", row.counterArgument).param("uncertainty", row.uncertainty)
            .param("terms", row.trade?.let(TradeTermsJson::encode), Types.VARCHAR)
            .param("blocks", Json.encodeToString(row.blocks.sorted())).update()
    }
}

internal fun readRecommendation(rs: java.sql.ResultSet): RecommendationDraft {
    val uid = InstrumentUid(rs.getString("instrument_uid"))
    val thesis = InvestmentThesis(Stance.valueOf(rs.getString("stance")), rs.getString("business_view"),
        rs.getString("valuation_view"), rs.getInt("horizon_days"))
    return RecommendationDraft(uid, rs.getString("code"), Advice.valueOf(rs.getString("action")), thesis,
        rs.getObject("valid_until", LocalDate::class.java),
        Json.parseToJsonElement(rs.getString("evidence")).jsonArray.map { it.jsonPrimitive.content },
        rs.getString("reason"), rs.getString("counter_argument"), rs.getString("uncertainty"),
        trade = rs.getString("trade_terms")?.let(TradeTermsJson::decode))
}
