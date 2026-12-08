package ru.enzolu.invest.storage.market

import java.sql.Types
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.SecurityInfoRepository
import ru.enzolu.invest.storage.json.BondScheduleJson
import ru.enzolu.invest.storage.json.storageJson
import ru.enzolu.invest.storage.json.toDomain
import ru.enzolu.invest.storage.json.toJson

@Repository
class JdbcSecurityInfoRepository(private val jdbc: JdbcClient) : SecurityInfoRepository {

    override fun upsert(info: SecurityInfo) {
        jdbc.sql(
            """
            insert into security_info
                (secid, emitter_id, bond_type, bond_subtype, has_default, has_technical_default, fetched_at,
                 security_type, sec_subtype, qualified_only)
            values (:secid, :emitterId, :bondType, :bondSubtype, :hasDefault, :hasTechnicalDefault, :fetchedAt,
                    :securityType, :secSubtype, :qualifiedOnly)
            on conflict (secid) do update set
                emitter_id = excluded.emitter_id, bond_type = excluded.bond_type, bond_subtype = excluded.bond_subtype,
                has_default = excluded.has_default, has_technical_default = excluded.has_technical_default,
                fetched_at = excluded.fetched_at, security_type = excluded.security_type,
                sec_subtype = excluded.sec_subtype, qualified_only = excluded.qualified_only
            """,
        )
            .param("secid", info.secid)
            .param("emitterId", info.emitterId, Types.VARCHAR)
            .param("bondType", info.bondType, Types.VARCHAR)
            .param("bondSubtype", info.bondSubtype, Types.VARCHAR)
            .param("hasDefault", info.hasDefault)
            .param("hasTechnicalDefault", info.hasTechnicalDefault)
            .param("securityType", info.securityType, Types.VARCHAR)
            .param("secSubtype", info.secSubtype, Types.VARCHAR)
            .param("qualifiedOnly", info.qualifiedOnly, Types.BOOLEAN)
            .param("fetchedAt", OffsetDateTime.ofInstant(info.fetchedAt, ZoneOffset.UTC))
            .update()
    }

    override fun findBySecids(secids: Collection<String>): List<SecurityInfo> {
        if (secids.isEmpty()) return emptyList()
        return jdbc.sql("select * from security_info where secid in (:secids) order by secid")
            .param("secids", secids.toList())
            .query(
                RowMapper { rs, _ ->
                    SecurityInfo(
                        secid = rs.getString("secid"),
                        emitterId = rs.getString("emitter_id"),
                        bondType = rs.getString("bond_type"),
                        bondSubtype = rs.getString("bond_subtype"),
                        hasDefault = rs.getBoolean("has_default"),
                        hasTechnicalDefault = rs.getBoolean("has_technical_default"),
                        fetchedAt = rs.getObject("fetched_at", OffsetDateTime::class.java).toInstant(),
                        securityType = rs.getString("security_type"),
                        secSubtype = rs.getString("sec_subtype"),
                        qualifiedOnly = rs.getObject("qualified_only", Boolean::class.javaObjectType),
                    )
                },
            )
            .list()
    }
}

@Repository
class JdbcBondScheduleRepository(private val jdbc: JdbcClient) : BondScheduleRepository {

    override fun upsert(schedule: BondSchedule) {
        val body = BondScheduleJson(
            coupons = schedule.coupons.map { it.toJson() },
            amortizations = schedule.amortizations.map { it.toJson() },
            offers = schedule.offers.map { it.toJson() },
        )
        jdbc.sql(
            """
            insert into bond_schedule (secid, face_unit, schedule, fetched_at)
            values (:secid, :faceUnit, cast(:schedule as jsonb), :fetchedAt)
            on conflict (secid) do update set
                face_unit = excluded.face_unit, schedule = excluded.schedule, fetched_at = excluded.fetched_at
            """,
        )
            .param("secid", schedule.secid)
            .param("faceUnit", schedule.faceUnit.code)
            .param("schedule", storageJson.encodeToString(BondScheduleJson.serializer(), body))
            .param("fetchedAt", OffsetDateTime.ofInstant(schedule.fetchedAt, ZoneOffset.UTC))
            .update()
    }

    override fun findBySecids(secids: Collection<String>): List<BondSchedule> {
        if (secids.isEmpty()) return emptyList()
        return jdbc.sql(
            """
            select secid, face_unit, schedule::text as schedule, fetched_at from bond_schedule
            where secid in (:secids)
            order by secid
            """,
        )
            .param("secids", secids.toList())
            .query(
                RowMapper { rs, _ ->
                    val body = storageJson.decodeFromString(BondScheduleJson.serializer(), rs.getString("schedule"))
                    BondSchedule(
                        secid = rs.getString("secid"),
                        faceUnit = CurrencyCode(rs.getString("face_unit")),
                        coupons = body.coupons.map { it.toDomain() },
                        amortizations = body.amortizations.map { it.toDomain() },
                        offers = body.offers.map { it.toDomain() },
                        fetchedAt = rs.getObject("fetched_at", OffsetDateTime::class.java).toInstant(),
                    )
                },
            )
            .list()
    }
}
