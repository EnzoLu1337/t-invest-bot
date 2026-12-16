package ru.enzolu.invest.digest.render

import java.time.format.DateTimeFormatter
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.domain.time.MOSCOW

private val snapshotTime = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)

internal fun performanceLines(analysis: AccountAnalysis): List<String> = buildList {
    val comparison = analysis.comparison
    val twr = analysis.returns.twr
    if (twr == null) {
        add("Недостаточно данных для TWR.")
    } else {
        add("Период: ${RuFormat.date(twr.from)} → ${RuFormat.date(twr.to)}")
        add(buildString {
            append("TWR: ${RuFormat.performance(twr.totalReturn)}")
            append(" · MCFTR ${analysis.returns.mcftr?.let(RuFormat::performance) ?: "нет данных"}")
            analysis.policy?.benchmark?.let { append(" · бенчмарк политики ${RuFormat.performance(it)} (упрощённый)") }
        })
        comparison?.mcftr?.let { pair ->
            if (pair.start.date != twr.from || pair.end.date != twr.to) {
                add("Закрытия индексов: ${RuFormat.date(pair.start.date)} и ${RuFormat.date(pair.end.date)}")
            }
        }
        if (comparison != null) {
            val deposits = requireNotNull(comparison.deposits)
            val withdrawals = requireNotNull(comparison.withdrawals)
            add("Финансовый результат: ${RuFormat.signedMoney(requireNotNull(comparison.profit))}")
            add("Пополнения: ${RuFormat.money(deposits)} · выводы: ${RuFormat.money(-withdrawals)} · " +
                "чистый поток: ${RuFormat.signedMoney(deposits + withdrawals)}")
        }
        add("По снимкам: просадка сейчас ${RuFormat.performance(twr.currentDrawdown)}, максимальная ${RuFormat.performance(twr.maxDrawdown)}")
        if (comparison != null) {
            add(if (comparison.recovered) "История частично восстановлена. Полнота операций не подтверждена."
                else "Данные подтверждены.")
            if (comparison.links.any { link -> link.transfers.any { it.ts < link.end.takenAt && !it.amount.isZero() } }) {
                add("TWR приблизительный: переводы учтены на момент следующего снимка.")
            }
            if (comparison.sparse) add("Есть торговые дни без снимков. Просадка между снимками могла быть больше.")
        }
    }
    val last = comparison?.links?.last() ?: return@buildList
    add("С предыдущего снимка (${snapshotTime.format(last.start.takenAt)} МСК)")
    val change = "Изменение стоимости: ${RuFormat.signedMoney(last.change)}"
    val profit = last.profit
    if (profit == null) {
        add(change)
        add(if (!last.end.operationsSynced) "Результат без переводов не рассчитан: операции не загружены."
            else "Результат без переводов не рассчитан: разные валюты.")
    } else {
        add("$change · переводы: ${RuFormat.signedMoney(requireNotNull(last.flow))}")
        add("Результат без переводов: ${RuFormat.signedMoney(profit)} · доходность " +
            (last.rate?.let(RuFormat::performance) ?: "не рассчитана"))
    }
}
