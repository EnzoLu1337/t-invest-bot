package ru.enzolu.invest.digest.analysis

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.FinancialObservations
import ru.enzolu.invest.domain.port.FinancialReading
import ru.enzolu.invest.domain.port.Indicator
import ru.enzolu.invest.domain.port.Issuer
import ru.enzolu.invest.domain.port.ResearchPages

private val relativeLimit = Ratio.ofPercent("20")
private val marginLimit = Pp("2".toBigDecimal())
private val leverageLimit = "0.5".toBigDecimal()

internal fun Indicator.material(reading: FinancialReading): Boolean {
    val old = reading.prior ?: return false
    val current = reading.value
    if (old.compareTo(current) == 0) return false
    if (this in setOf(Indicator.PROFIT, Indicator.NET_MARGIN) && old.signum() != current.signum()) return true
    val difference = (current - old).abs()
    return when (this) {
        Indicator.NET_MARGIN, Indicator.EBITDA_MARGIN -> Pp(difference.movePointRight(2)) >= marginLimit
        Indicator.LEVERAGE -> difference >= leverageLimit
        else -> old.signum() != 0 && difference >= old.abs() * relativeLimit.value
    }
}

internal enum class UpdateKind { FIRST, NEW_PERIOD, REVISION, UNCHANGED }

internal class FinancialUpdate(val current: FinancialObservation, val previous: FinancialObservation?) {
    val kind = when {
        previous == null -> UpdateKind.FIRST
        current.period > previous.period -> UpdateKind.NEW_PERIOD
        current.figures.any { (metric, reading) ->
            previous.figures[metric]?.value?.compareTo(reading.value) != 0
        } -> UpdateKind.REVISION
        else -> UpdateKind.UNCHANGED
    }
    val comparison = if (kind == UpdateKind.REVISION) current.figures.mapValues { (metric, reading) ->
        reading.copy(prior = previous?.figures?.get(metric)?.value)
    } else current.figures
    val significant = comparison.filter { (metric, reading) -> metric.material(reading) }
    val trigger = kind in setOf(UpdateKind.NEW_PERIOD, UpdateKind.REVISION) && significant.isNotEmpty()
}

class FinancialMonitor(
    private val pages: ResearchPages,
    private val history: FinancialObservations,
    private val clock: Clock,
) {
    private val retryAfter = mutableMapOf<Issuer, Instant>()

    @Synchronized
    fun refresh(): Int {
        val now = clock.instant()
        val saved = history.recent(now)
        var missing = 0
        for (issuer in Issuer.entries) {
            val last = saved[issuer]?.firstOrNull()
            if (last?.week == FinancialObservation.weekOf(now)) continue
            if (retryAfter[issuer]?.isAfter(now) == true) {
                missing++
                continue
            }
            try {
                val observation = issuer.read(now)
                require(last == null || observation.period >= last.period)
                history.append(observation)
                retryAfter.remove(issuer)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            } catch (_: Exception) {
                retryAfter[issuer] = now.plusSeconds(3600)
                missing++
            }
        }
        return missing
    }

    internal fun stored(at: Instant): Map<Issuer, FinancialUpdate> = history.recent(at)
        .filterValues { it.firstOrNull()?.week == FinancialObservation.weekOf(at) }
        .mapValues { (_, rows) -> FinancialUpdate(rows.first(), rows.getOrNull(1)) }

    private fun Issuer.read(at: Instant): FinancialObservation {
        fun amount(current: Money, prior: Money?): FinancialReading {
            require(current.currency == currency && (prior == null || prior.currency == currency))
            return FinancialReading(current.amount, prior?.amount)
        }
        fun annual(year: Int, vararg entries: Pair<Indicator, FinancialReading>) =
            FinancialObservation(this, at, LocalDate.of(year, 12, 31), mapOf(*entries))
        return when (this) {
            Issuer.PHOR, Issuer.GMKN -> {
                val rows = if (this == Issuer.PHOR) {
                    val report = requireNotNull(pages.latestAnnualReport())
                    pages.annualFigures(report).also { require(it.map { row -> row.year } == report.years.toList()) }
                } else pages.nornickelFigures().also { require(it.map { row -> row.year } == listOf(2024, 2025)) }
                val last = rows.last()
                val old = rows[rows.lastIndex - 1]
                annual(last.year,
                    Indicator.REVENUE to amount(last.revenue, old.revenue),
                    Indicator.PROFIT to amount(last.profit, old.profit),
                    Indicator.EBITDA to amount(last.ebitda, old.ebitda),
                    Indicator.NET_DEBT to amount(last.netDebt, old.netDebt),
                    Indicator.LEVERAGE to FinancialReading(last.netDebtToEbitda, old.netDebtToEbitda))
            }
            Issuer.MGNT -> {
                val rows = pages.magnitFigures()
                require(rows.size == 5 && rows.zipWithNext().all { (a, b) -> b.year == a.year + 1 })
                val last = rows.last()
                val old = rows[3]
                annual(last.year,
                    Indicator.REVENUE to amount(last.revenue, old.revenue),
                    Indicator.EBITDA_MARGIN to FinancialReading(last.ebitdaMargin.value, old.ebitdaMargin.value),
                    Indicator.NET_MARGIN to FinancialReading(last.netMargin.value, old.netMargin.value),
                    Indicator.LEVERAGE to FinancialReading(last.leverage, old.leverage))
            }
            Issuer.HYDR -> {
                val rows = pages.rusHydroFigures()
                require(rows.map { it.year } == listOf(2023, 2024, 2025))
                val last = rows.last()
                val old = rows[1]
                annual(last.year,
                    Indicator.PROFIT to amount(last.profit, old.profit),
                    Indicator.EBITDA to amount(last.ebitda, old.ebitda),
                    Indicator.EBITDA_MARGIN to FinancialReading(last.ebitdaMargin.value, old.ebitdaMargin.value),
                    Indicator.NET_MARGIN to FinancialReading(last.netMargin.value, old.netMargin.value))
            }
            Issuer.PLZL -> {
                val rows = pages.polyusFigures()
                require(rows.size == 3 && rows.zipWithNext().all { (a, b) -> b.year == a.year + 1 })
                val last = rows.last()
                val old = rows[1]
                annual(last.year,
                    Indicator.REVENUE to amount(last.revenue, old.revenue),
                    Indicator.GOLD_THOUSAND_OZ to FinancialReading(last.goldThousandOunces.toBigDecimal(), old.goldThousandOunces.toBigDecimal()),
                    Indicator.TCC_PER_OZ to amount(last.tccPerOunce, old.tccPerOunce))
            }
            Issuer.YDEX -> {
                val release = pages.yandexReleases().first()
                val data = requireNotNull(pages.yandexFigures(release))
                val last = data.quarter
                val old = data.priorQuarter
                FinancialObservation(this, at, release.date, mapOf(
                    Indicator.REVENUE to amount(last.revenue, old?.revenue),
                    Indicator.PROFIT to amount(last.profit, old?.profit),
                    Indicator.ADJUSTED_EBITDA to amount(last.adjustedEbitda, old?.adjustedEbitda)))
            }
        }
    }
}
