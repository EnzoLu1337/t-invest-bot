package ru.enzolu.invest.storage

import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset.UTC
import java.time.temporal.ChronoUnit.MICROS
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.canonical
import ru.enzolu.invest.domain.port.LlmCall
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.LlmTask
import ru.enzolu.invest.domain.port.LlmUsage
import ru.enzolu.invest.domain.time.moscowDate

@Repository
class JdbcLlmLedger(private val jdbc: JdbcClient) : LlmLedger {
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    override fun reserve(at: Instant, task: LlmTask, model: String?, limit: Int): Long? {
        val day = at.moscowDate()
        // Serialize admission only. A second statement sees reservations committed while waiting.
        jdbc.sql("select pg_advisory_xact_lock(761036, :day)")
            .param("day", day.toEpochDay().toInt()).query { _, _ -> true }.single()
        return jdbc.sql("""
            insert into llm_call (started_at, moscow_day, task, model)
            select :at, :day, :task, :model
            where (select count(*) from llm_call where moscow_day = :day) < :cap
            returning id
        """.trimIndent()).param("at", at.truncatedTo(MICROS).atOffset(UTC)).param("day", day)
            .param("task", task.name).param("model", model, Types.VARCHAR).param("cap", limit)
            .query(Long::class.java).optional().orElse(null)
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    override fun finish(id: Long, result: LlmUsage) {
        check(jdbc.sql("""
            update llm_call set successful = :ok, cost_usd = :cost, estimated = :estimated, tokens_in = :input,
                tokens_out = :output, tokens_cached = :cached where id = :id and successful is null
        """.trimIndent()).param("id", id).param("ok", result.successful).param("estimated", result.estimated)
            .param("cost", result.costUsd, Types.NUMERIC).param("input", result.input, Types.INTEGER)
            .param("output", result.output, Types.INTEGER).param("cached", result.cached, Types.INTEGER)
            .update() == 1)
    }

    override fun calls(day: LocalDate): List<LlmCall> =
        jdbc.sql("select * from llm_call where moscow_day = :day order by id").param("day", day).query { rs, _ ->
            val usage = (rs.getObject("successful") as Boolean?)?.let {
                LlmUsage(it, rs.getBigDecimal("cost_usd")?.canonical(), rs.getObject("tokens_in") as Int?,
                    rs.getObject("tokens_out") as Int?, rs.getObject("tokens_cached") as Int?, rs.getBoolean("estimated"))
            }
            LlmCall(LlmTask.valueOf(rs.getString("task")), rs.getString("model"), usage)
        }.list()
}
