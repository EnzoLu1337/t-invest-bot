package ru.enzolu.invest.digest.check

import java.math.BigDecimal
import ru.enzolu.invest.analytics.policy.*
import ru.enzolu.invest.digest.render.RuFormat
import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.FactorTag

/** Compare the requested size with the actual outcome. Only the next whole lot explains the maximum. */
internal class CheckLimits(private val done: CheckResult.Done, private val context: CheckContext) {
    private val inspection = context.inspection
    private val outcome = inspection.result.outcomes.single()
    private val max = inspection.maximum.outcomes.single().lots
    private val profile = context.profile
    private val holdings = (done.before.holdings + done.result.after.holdings + inspection.maximum.after.holdings)
        .distinctBy { it.uid }

    fun lines(compact: Boolean) = buildList {
        val cost = inspection.requestedCost
        if (cost != null && cost > done.before.cashRub) {
            add("⚠️ На весь запрос не хватает денег.")
            add("Нужно с комиссией: ${rub(cost)}")
            add("Доступно: ${rub(done.before.cashRub)}")
            add("Не хватает: ${rub(cost - done.before.cashRub)}")
        }
        val hard = outcome.notes.filterIsInstance<HardRuleBlock>().firstOrNull()?.reason
        if (cost == null) {
            if (hard == HardRule.ILLIQUID) add(turnover())
            if (hard == HardRule.RATING_BELOW_MINIMUM || hard == HardRule.RATING_UNKNOWN) add(rating())
            return@buildList
        }
        val binding = inspection.next.filter { it.breached }
        if (max < Int.MAX_VALUE) {
            val causes = if (inspection.cashBinds) "не хватает денег с учётом комиссии"
                else binding.joinToString { label(it).replaceFirstChar(Char::lowercase) }
            add("Почему не ${max + 1} ${lotsLabel(max + 1)}: $causes.")
        }
        if (max == 0 && inspection.cashBinds) return@buildList
        val reduced = outcome.lots != outcome.trade.lots
        if (reduced) {
            val violations = inspection.requested.filter { it.breached }
            if (violations.isNotEmpty()) add("<b>При запросе ${outcome.trade.lots} ${lotsLabel(outcome.trade.lots)}</b>")
            for (row in violations) {
                val levels = row.levels
                val level = if (levels == null || row.actual > levels.hard) "жёсткий" else "мягкий"
                if (row.minimum) add("⚠️ Остаток ниже минимума: ${percent(row.actual)} · минимум ${percent(row.threshold)}")
                else add("⚠️ Превышен $level лимит: ${label(row)} · ${percent(row.actual)}")
            }
        }
        if (outcome.lots > 0) {
            add("<b>При расчёте на ${outcome.lots} ${lotsLabel(outcome.lots)}</b>")
            add(turnover())
            if (done.instrument.type == InstrumentType.BOND && !profile.governmentBond) add(rating())
        } else add("<b>Сейчас, без покупки</b>")
        val rows = inspection.allowed + inspection.requested.filter { req -> inspection.allowed.none(req::sameConstraint) }
        for (row in rows) {
            val requested = inspection.requested.find(row::sameConstraint)
            val next = binding.find(row::sameConstraint)
            val affected = requested?.breached == true || next != null
            if (compact && !affected && !primary(row)) continue
            val current = inspection.allowed.find(row::sameConstraint)
            val initial = inspection.before.find(row::sameConstraint)
            val actual = when {
                current == null -> "нет позиции"
                row.key == LimitKey.FACTOR_SHARE && initial != null && outcome.lots > 0 ->
                    "${percent(initial.actual)} → ${percent(current.actual)}"
                else -> percent(current.actual)
            }
            val levels = row.levels
            val threshold = when {
                row.minimum -> "минимум ${percent(row.threshold)} (жёсткий)"
                levels == null -> "жёсткий лимит ${percent(row.threshold)}"
                compact && !affected -> "мягкий лимит ${percent(row.threshold)}"
                else -> "лимит ${percent(row.threshold)} (мягкий), жёсткий ${percent(levels.hard)}"
            }
            val margin = current?.let {
                val diff = it.margin.value.abs()
                val value = if (diff.signum() != 0 && diff < BigDecimal("0.01")) "менее 0,01" else RuFormat.number(diff, 2)
                " · ${if (it.breached) "нарушение" else "запас"} $value п. п."
            }.orEmpty()
            val title = label(row).replaceFirstChar(Char::uppercase)
            add("$title: $actual · $threshold" + if (compact && !affected) "" else margin)
            if (!compact && next != null && !inspection.cashBinds) add("Следующий объём: ${max + 1} ${lotsLabel(max + 1)}, доля ${percent(next.actual)}")
            val tag = row.limit?.tag
            if (!compact && tag != null) {
                val names = holdings.filter { tag in it.profile.tags }.map { name(it.uid) }.sorted()
                if (names.isNotEmpty()) add("Состав фактора «${factor(tag)}»: ${names.joinToString()}")
                if (tag == FactorTag.BANKS) add("Лимит учитывает весь финансовый сектор с учётом ручных поправок.")
            }
        }
    }

    private fun primary(row: LimitReading) = when (row.key) {
        LimitKey.TRANCHE_SHARE_OF_CASH -> true
        LimitKey.POSITION_SHARE -> row.subject == done.instrument.uid.value
        LimitKey.ISSUER_SHARE -> row.subject == profile.issuerGroup.value && profile.issuerKnown && !row.subject.startsWith("uid:")
        else -> row.rule != null
    }

    private fun name(uid: InstrumentUid) = escapeHtml(context.tickers[uid] ?: "нет тикера")

    private fun label(row: LimitReading): String = when (row.key) {
        LimitKey.POSITION_SHARE -> "доля позиции ${name(InstrumentUid(row.subject))}"
        LimitKey.ISSUER_SHARE -> {
            val names = holdings.filter { it.profile.issuerGroup.value == row.subject && it.type != InstrumentType.ETF && !it.profile.governmentBond }
            val unknown = row.subject.startsWith("uid:") || names.any { !it.profile.issuerKnown }
            if (unknown) "эмитент неизвестен (${names.firstOrNull()?.let { name(it.uid) } ?: name(done.instrument.uid)})"
            else "группа эмитента ${names.firstOrNull()?.let { name(it.uid) } ?: name(done.instrument.uid)}"
        }
        LimitKey.SECTOR_SHARE -> "доля сектора ${if (row.subject == "unknown") "без классификации" else escapeHtml(row.subject)}"
        LimitKey.FACTOR_SHARE -> "Фактор «${factor(requireNotNull(row.limit?.tag))}»"
        LimitKey.TRANCHE_SHARE_OF_CASH -> "доля покупки в свободных деньгах"
        null -> when (row.rule) {
            HardRule.MIN_CASH_AFTER_PLAN -> "остаток денег"
            HardRule.FLOATER_SHARE -> "доля флоатеров в облигациях"
            HardRule.CORPORATE_ISSUER_SHARE -> "корпоративные облигации группы эмитента"
            else -> error("Unknown constraint")
        }
    }

    private fun factor(tag: FactorTag) = when (tag) {
        FactorTag.BANKS -> "Финансовый сектор"
        FactorTag.RATE_SENSITIVE -> "Чувствительность к ставке"
        FactorTag.EXPORTERS -> "Экспортёры"
        FactorTag.OIL_EXPORTERS -> "Экспортёры нефти"
    }

    private fun rating() = "Рейтинг выпуска: ${profile.rating?.value?.rating?.let { escapeHtml(it.toString()) } ?: "нет данных"}" +
        " · минимум ${context.limits.credit.corporateMinRating} (жёсткий)"

    private fun turnover(): String {
        val limits = context.limits.liquidity
        val minimum = if (done.instrument.type == InstrumentType.BOND) limits.bondsMinAvgDailyValueRub else limits.sharesMinAvgDailyValueRub
        if (minimum.signum() == 0) return "Порог ликвидности не задан."
        val avg = profile.averageTradedValue20
        val diff = avg?.minus(minimum)
        val gap = if (diff == null) "" else " · ${if (diff.signum() < 0) "не хватает" else "запас"} ${compactRub(diff.abs())}"
        return "Средний оборот: ${avg?.let(::compactRub) ?: "нет данных"} · минимум ${compactRub(minimum)} (жёсткий)$gap"
    }

    private fun compactRub(value: BigDecimal) = when {
        value >= BigDecimal("1000000000") -> "${RuFormat.number(value.movePointLeft(9), 2)} млрд ₽"
        value >= BigDecimal("1000000") -> "${RuFormat.number(value.movePointLeft(6), 2)} млн ₽"
        else -> rub(value)
    }

    private fun percent(value: Ratio) = RuFormat.percentValue(value.toPercent())
    private fun rub(value: BigDecimal) = "${RuFormat.number(value, 2)} ₽"
}
