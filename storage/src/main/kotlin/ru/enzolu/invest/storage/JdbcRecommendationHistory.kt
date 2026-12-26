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
import ru.enzolu.invest.domain.digest.CloseReason
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.InvestmentThesis
import ru.enzolu.invest.domain.digest.Recommendation
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.Stance
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.RecommendationHistory
import ru.enzolu.invest.domain.port.IssuedRecommendation

/** The SENT transition publishes all rows atomically, including after recovery. */
@Repository
class JdbcRecommendationHistory(private val jdbc: JdbcClient) : RecommendationHistory {
    private val published = listOf("OFFICIAL", "REVIEW")
    private val official = listOf("OFFICIAL")

    override fun executedBuys(uids: Set<InstrumentUid>, through: LocalDate) = executedBuys(uids, through, published)
    override fun officialExecutedBuys(uids: Set<InstrumentUid>, through: LocalDate) = executedBuys(uids, through, official)

    private fun executedBuys(uids: Set<InstrumentUid>, through: LocalDate, roles: List<String>): List<ru.enzolu.invest.domain.digest.ExecutedBuy> {
        if (uids.isEmpty()) return emptyList()
        return jdbc.sql("""
            select distinct on (d.instrument_uid, d.trade_terms ->> 'accountId')
                d.instrument_uid, d.trade_terms ->> 'accountId' as account_id, c.closed_at, d.reason
            from digest_trade_close c join digest_run f on f.id = c.run_id
            join digest_recommendation d on d.run_id = c.issued_run_id and d.instrument_uid = c.instrument_uid
            join digest_run i on i.id = d.run_id
            where d.instrument_uid in (:uids) and d.action = 'BUY' and c.reason = 'EXECUTED'
              and f.run_date <= :through and f.role in (:roles) and f.status = 'SENT'
              and i.run_date <= :through and i.role in (:roles) and i.status = 'SENT'
            order by d.instrument_uid, d.trade_terms ->> 'accountId', c.closed_at desc, d.run_id desc
        """.trimIndent()).param("uids", uids.map { it.value }).param("through", through).param("roles", roles).query { row, _ ->
            ru.enzolu.invest.domain.digest.ExecutedBuy(row.getLong("account_id"), InstrumentUid(row.getString("instrument_uid")),
                row.getTimestamp("closed_at").toInstant(), row.getString("reason"))
        }.list()
    }

    override fun unsettled(through: LocalDate) = unsettled(through, published)
    override fun officialUnsettled(through: LocalDate) = unsettled(through, official)

    private fun unsettled(through: LocalDate, roles: List<String>): List<Recommendation> {
        val uids = jdbc.sql("""
            select distinct d.instrument_uid from digest_recommendation d join digest_run r on r.id = d.run_id
            where d.trade_terms is not null and r.run_date <= :through and r.role in (:roles) and r.status = 'SENT'
              and not exists (select 1 from digest_trade_review v join digest_run f on f.id = v.run_id
                  where v.issued_run_id = d.run_id and v.instrument_uid = d.instrument_uid and v.kind <> 'UNCHANGED'
                  and f.run_date <= :through and f.role in (:roles) and f.status = 'SENT')
              and not exists (select 1 from digest_trade_close c join digest_run f on f.id = c.run_id
                  where c.issued_run_id = d.run_id and c.instrument_uid = d.instrument_uid
                  and f.run_date <= :through and f.role in (:roles) and f.status = 'SENT')
        """.trimIndent()).param("through", through).param("roles", roles).query { row, _ -> InstrumentUid(row.getString(1)) }.list().toSet()
        return read(uids, through, roles).filter { it.draft.trade != null }
    }

    override fun issued(from: LocalDate, through: LocalDate) = jdbc.sql("""
        select r.run_date, d.* from digest_recommendation d join digest_run r on d.run_id = r.id
        where r.role in ('OFFICIAL', 'REVIEW') and r.status = 'SENT' and d.blocks = '[]'::jsonb
            and r.run_date between :start and :end
        order by r.run_date desc, d.code
    """.trimIndent()).param("start", from).param("end", through).query { rs, _ ->
        rs.getObject("run_date", LocalDate::class.java) to readRecommendation(rs)
    }.list()

    override fun issuedDetailed(from: LocalDate, through: LocalDate): List<IssuedRecommendation> {
        val rows = jdbc.sql("""
        select r.run_date, r.id as run_id, r.role as issue_role, d.*,
            official_trigger.confirmed_at as official_triggered_at,
            official_trigger.finished_at as official_trigger_published_at,
            exists (select 1 from digest_trade_trigger t join digest_run f on f.id = t.run_id
                where t.confirmed_at < :cutoff and t.issued_run_id = d.run_id and t.instrument_uid = d.instrument_uid
                  and f.finished_at < :cutoff and f.run_date <= :through and f.role in ('OFFICIAL', 'REVIEW') and f.status = 'SENT') as triggered,
            (select c.reason from digest_trade_close c join digest_run f on f.id = c.run_id
                where c.closed_at < :cutoff and c.issued_run_id = d.run_id and c.instrument_uid = d.instrument_uid
                  and f.finished_at < :cutoff and f.run_date <= :through and f.role in ('OFFICIAL', 'REVIEW') and f.status = 'SENT'
                order by f.run_date desc, c.closed_at desc, f.id desc limit 1) as close_reason,
            exists (select 1 from digest_trade_review v join digest_run f on f.id = v.run_id
                where v.issued_run_id = d.run_id and v.instrument_uid = d.instrument_uid
                  and v.kind = 'CANCELLED' and f.finished_at < :cutoff and f.run_date <= :through
                  and f.role in ('OFFICIAL', 'REVIEW') and f.status = 'SENT') as cancelled
        from digest_recommendation d join digest_run r on d.run_id = r.id
        left join lateral (
            select t.confirmed_at, f.finished_at
            from digest_trade_trigger t join digest_run f on f.id = t.run_id
            where r.role = 'OFFICIAL' and t.issued_run_id = d.run_id and t.instrument_uid = d.instrument_uid
              and f.role = 'OFFICIAL' and f.status = 'SENT' and f.run_date <= :through
              and t.confirmed_at > r.finished_at and t.confirmed_at <= f.finished_at and f.finished_at < :cutoff
            order by f.finished_at, t.confirmed_at, f.id limit 1
        ) official_trigger on true
        where r.role in ('OFFICIAL', 'REVIEW') and r.status = 'SENT'
            and r.finished_at < :cutoff and r.run_date between :start and :end
        order by r.run_date desc, r.id desc, d.code
    """.trimIndent()).param("start", from).param("end", through).param("through", through)
        .param("cutoff", java.sql.Timestamp.from(through.plusDays(1).atStartOfDay(java.time.ZoneId.of("Europe/Moscow")).toInstant()))
        .query { rs, _ ->
        IssuedRecommendation(
            rs.getObject("run_date", LocalDate::class.java),
            rs.getLong("run_id"),
            readRecommendation(rs),
            rs.getBoolean("triggered"),
            rs.getString("close_reason")?.let(CloseReason::valueOf),
            rs.getBoolean("cancelled"),
            official = rs.getString("issue_role") == "OFFICIAL",
            officialTriggeredAt = rs.getTimestamp("official_triggered_at")?.toInstant(),
            officialTriggerPublishedAt = rs.getTimestamp("official_trigger_published_at")?.toInstant(),
        )
    }.list()
        return rows.groupBy { it.draft.uid }.flatMap { (_, history) ->
            var previous: IssuedRecommendation? = null
            history.sortedWith(compareBy({ it.date }, { it.runId })).map { current ->
                val changed = previous?.draft?.thesis != current.draft.thesis
                val enriched = current.copy(
                    version = (previous?.version ?: 0) + if (changed) 1 else 0,
                    previousRunId = previous?.runId,
                )
                previous = enriched
                enriched
            }
        }.sortedWith(compareByDescending<IssuedRecommendation> { it.date }.thenBy { it.draft.code })
    }

    override fun latest(uids: Set<InstrumentUid>, through: LocalDate): List<Recommendation> =
        latest(uids, through, published)

    override fun officialLatest(uids: Set<InstrumentUid>, through: LocalDate) = latest(uids, through, official)

    private fun latest(uids: Set<InstrumentUid>, through: LocalDate, roles: List<String>) =
        read(uids, through, roles).filter { it.draft.action != Advice.CANCEL && it.draft.validUntil >= through }

    private fun read(uids: Set<InstrumentUid>, through: LocalDate, roles: List<String>): List<Recommendation> {
        if (uids.isEmpty()) return emptyList()
        val current = linkedMapOf<InstrumentUid, Recommendation>()
        jdbc.sql("""
            select d.*, r.run_date, r.finished_at, review.kind as review_kind,
                review.id as reviewed_id, review.run_date as reviewed_date,
                (select min(t.confirmed_at) from digest_trade_trigger t join digest_run f on f.id = t.run_id
                    where t.issued_run_id = d.run_id and t.instrument_uid = d.instrument_uid
                    and f.run_date <= :through and f.role in (:roles) and f.status = 'SENT') as triggered_at,
                exists (select 1 from digest_trade_close c join digest_run f on f.id = c.run_id
                    where c.issued_run_id = d.run_id and c.instrument_uid = d.instrument_uid
                    and f.run_date <= :through and f.role in (:roles) and f.status = 'SENT') as closed
            from digest_recommendation d join digest_run r on r.id = d.run_id
            left join lateral (
                select v.kind, f.id, f.run_date from digest_trade_review v join digest_run f on f.id = v.run_id
                where v.issued_run_id = d.run_id and v.instrument_uid = d.instrument_uid
                  and f.run_date <= :through and f.role in (:roles) and f.status = 'SENT'
                order by f.run_date desc, f.id desc limit 1
            ) review on true
            where d.instrument_uid in (:uids) and r.run_date <= :through
              and r.role in (:roles) and r.status = 'SENT' and d.blocks = '[]'::jsonb
            order by r.run_date, r.id, d.instrument_uid
        """.trimIndent()).param("uids", uids.map { it.value }).param("through", through).param("roles", roles).query { rs, _ ->
            val uid = InstrumentUid(rs.getString("instrument_uid"))
            if (rs.getBoolean("closed") || rs.getString("review_kind") == "CANCELLED") {
                current.remove(uid)
                return@query Unit
            }
            val day = rs.getObject("run_date", LocalDate::class.java)
            val runId = rs.getLong("run_id")
            val draft = readRecommendation(rs)
            val thesis = draft.thesis
            val previous = current[uid]
            // Fact ids are local to an issue. A renumbering must not create another version.
            val same = draft.trade == null && previous != null && previous.draft.validUntil >= day &&
                previous.draft.copy(evidence = draft.evidence, code = draft.code) == draft
            val version = (previous?.version ?: 0) + if (previous?.draft?.thesis == thesis) 0 else 1
            val reviewed = rs.getString("review_kind") == "UNCHANGED"
            val confirmed = if (reviewed) rs.getObject("reviewed_date", LocalDate::class.java) else day
            current[uid] = Recommendation(draft, if (same) previous.createdRunId else runId,
                if (reviewed) rs.getLong("reviewed_id") else runId,
                if (same) previous.previousRunId else previous?.createdRunId, version, thesis.reviewBy(confirmed),
                rs.getTimestamp("finished_at").toInstant().takeIf { draft.trade != null },
                rs.getTimestamp("triggered_at")?.toInstant())
        }.list()
        return current.values.toList()
    }
}

/** Called only inside the same locked transaction as the archive and message parts. */
internal fun stageRecommendations(jdbc: JdbcClient, runId: Long, archive: DigestArchive) {
    val known = archive.facts.facts.mapTo(hashSetOf()) { it.id }
    require(archive.recommendations.distinctBy { it.uid }.size == archive.recommendations.size)
    require(archive.reminders.all { reminder ->
        reminder.action == Advice.WATCH && reminder.blocks.isEmpty() &&
            reminder.validUntil >= archive.facts.date && reminder.evidence.all { it in known }
    })
    for (review in archive.tradeReviews) {
        require(review.evidence.isNotEmpty() && review.evidence.all { it in known })
        require(archive.tradeCloses.none { it.uid == review.uid })
        require((review.kind == ru.enzolu.invest.domain.digest.ReviewKind.MODIFIED) ==
            archive.recommendations.any { it.uid == review.uid && it.trade != null })
        jdbc.sql("""
            insert into digest_trade_review (run_id, issued_run_id, instrument_uid, kind, reason, evidence)
            select r.id, d.run_id, d.instrument_uid, :kind, :reason, cast(:evidence as jsonb)
            from digest_run r join digest_recommendation d on d.run_id = :issued and d.instrument_uid = :uid
            join digest_run i on i.id = d.run_id
            where r.id = :id and r.role in ('OFFICIAL', 'REVIEW') and d.trade_terms is not null
              and i.role in ('OFFICIAL', 'REVIEW') and i.status = 'SENT' and i.run_date < r.run_date
        """.trimIndent()).param("id", runId).param("issued", review.issuedRunId).param("uid", review.uid.value)
            .param("kind", review.kind.name).param("reason", review.reason)
            .param("evidence", Json.encodeToString(review.evidence)).update()
    }
    for (trigger in archive.tradeTriggers) {
        jdbc.sql("""
            insert into digest_trade_trigger (run_id, issued_run_id, instrument_uid, confirmed_at)
            select r.id, d.run_id, d.instrument_uid, :at
            from digest_run r join digest_recommendation d on d.run_id = :issued and d.instrument_uid = :uid
            join digest_run i on i.id = d.run_id
            where r.id = :id and r.role in ('OFFICIAL', 'REVIEW') and (d.trade_terms -> 'levels' ->> 'min' is not null
                or d.trade_terms ->> 'onEvent' is not null)
              and i.role in ('OFFICIAL', 'REVIEW') and i.status = 'SENT' and i.run_date < r.run_date
              and i.finished_at < :at
        """.trimIndent()).param("id", runId).param("issued", trigger.issuedRunId).param("uid", trigger.uid.value)
            .param("at", java.sql.Timestamp.from(trigger.at)).update()
    }
    for (event in archive.tradeCloses) {
        val inserted = jdbc.sql("""
            insert into digest_trade_close (run_id, issued_run_id, instrument_uid, closed_at, quantity, average_rub, reason)
            select r.id, d.run_id, d.instrument_uid, :at, :quantity, :average, :reason
            from digest_run r join digest_recommendation d on d.run_id = :issued and d.instrument_uid = :uid
            join digest_run i on i.id = d.run_id
            where r.id = :id and r.role in ('OFFICIAL', 'REVIEW') and d.trade_terms is not null
              and i.role in ('OFFICIAL', 'REVIEW') and i.status = 'SENT'
              and (i.run_date < r.run_date or
                  (i.run_date = r.run_date and i.id < r.id and i.finished_at < :at and :at <= r.started_at))
        """.trimIndent()).param("id", runId).param("issued", event.issuedRunId).param("uid", event.uid.value)
            .param("at", java.sql.Timestamp.from(event.at)).param("quantity", event.quantity, Types.NUMERIC)
            .param("average", event.averageRub, Types.NUMERIC).param("reason", event.reason.name).update()
        require(inserted == 1) { "A closure requires an earlier published trade for this instrument" }
    }
    if (archive.recommendations.isEmpty()) return
    for (row in archive.recommendations) {
        require(row.blocks.isNotEmpty() || (row.evidence.all { it in known } && row.validUntil >= archive.facts.date))
        jdbc.sql("""
            insert into digest_recommendation (run_id, instrument_uid, code, action, stance, business_view,
                valuation_view, horizon_days, valid_until, evidence, reason, counter_argument, uncertainty, blocks, trade_terms)
            select id, :uid, :code, :action, :stance, :business, :valuation, :horizon, :until,
                cast(:evidence as jsonb), :reason, :counter, :uncertainty, cast(:blocks as jsonb), cast(:terms as jsonb)
            from digest_run where id = :id and role in ('OFFICIAL', 'REVIEW')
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
        Json.parseToJsonElement(rs.getString("blocks")).jsonArray.map { it.jsonPrimitive.content }.toSet(),
        trade = rs.getString("trade_terms")?.let(TradeTermsJson::decode))
}
