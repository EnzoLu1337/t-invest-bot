package ru.enzolu.invest.storage

import java.sql.Types
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.port.Dialogue
import ru.enzolu.invest.domain.port.DialogueMemory
import ru.enzolu.invest.domain.port.Signal
import ru.enzolu.invest.domain.port.Topic

/** One private owner. Store normalized question and answer context in a single transaction. */
@Repository
class JdbcDialogueMemory(private val jdbc: JdbcClient) : DialogueMemory {
    override fun recent() = jdbc.sql("select * from assistant_dialogue order by id desc limit 10").query { rs, _ ->
        Dialogue(rs.getString("topics").split(',').map(Topic::valueOf).toSet(), rs.getString("instrument"),
            rs.getString("signals").split(',').map(Signal::valueOf).toSet())
    }.list().asReversed()

    @Transactional
    override fun append(turn: Dialogue) {
        jdbc.sql("select pg_advisory_xact_lock(761048, 0)").query { _, _ -> true }.single()
        jdbc.sql("insert into assistant_dialogue(topics, instrument, signals) values (:topics, :instrument, :signals)")
            .param("topics", turn.topics.joinToString(",")).param("instrument", turn.instrument, Types.VARCHAR)
            .param("signals", turn.signals.joinToString(",")).update()
        jdbc.sql("delete from assistant_dialogue where id in (select id from assistant_dialogue order by id desc offset 10)")
            .update()
    }
}
