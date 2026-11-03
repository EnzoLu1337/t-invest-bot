package ru.enzolu.invest.analytics.portfolio

import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.FxRate
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

/** One group of an allocation; [label] is display text (the tickers of an issuer group, otherwise the key). */
data class Slice(val key: String, val label: String, val value: Money, val weight: Ratio)

/** Allocation in [total]'s currency; positions without an FX rate are left out and listed in [unconverted]. */
data class Allocation(
    val total: Money,
    val byClass: List<Slice>,
    val bySector: List<Slice>,
    val byCurrency: List<Slice>,
    val byIssuer: List<Slice>,
    val unconverted: List<InstrumentUid>,
)

/** Spec §7.4 allocation by asset class, sector, currency and issuer. */
object AllocationCalculator {
    const val CASH = "CASH"
    const val UNKNOWN = "UNKNOWN"

    private class Item(val uid: InstrumentUid, val instrument: Instrument?, val currency: CurrencyCode, val value: Money)

    /**
     * [issuers] maps instruments to issuer groups (MOEX EMITTER_ID); [fx] converts market value and accrued interest
     * to the snapshot's base currency, each part by its own currency; a position counts in the currency view under
     * its market value currency. Null when positions plus cash are not positive.
     */
    fun of(
        snapshot: PortfolioSnapshot,
        instruments: Map<InstrumentUid, Instrument>,
        issuers: Map<InstrumentUid, String>,
        fx: Map<CurrencyCode, FxRate>,
    ): Allocation? {
        val base = snapshot.totalValue.currency
        val unconverted = mutableListOf<InstrumentUid>()
        val items = snapshot.positions.mapNotNull { position ->
            val converted = valueInBase(position, base, fx)
            if (converted == null) unconverted += position.instrumentUid
            converted?.let {
                Item(position.instrumentUid, instruments[position.instrumentUid], position.marketValue.currency, it)
            }
        }
        val cash = toBase(snapshot.cash, base, fx) ?: Money.zero(base)
        val total = items.map { it.value }.sum(base) + cash
        if (total.amount.signum() <= 0) return null

        fun slices(cashKey: String, keyOf: (Item) -> String, labelOf: (List<Item>) -> String? = { null }): List<Slice> {
            val groups = items.groupBy(keyOf).mapValues { (_, group) -> group.map { it.value }.sum(base) to labelOf(group) }
                .toMutableMap()
            if (!cash.isZero()) {
                val (value, label) = groups[cashKey] ?: (Money.zero(base) to null)
                groups[cashKey] = (value + cash) to label
            }
            return groups.map { (key, entry) -> Slice(key, entry.second ?: key, entry.first, Ratio.of(entry.first, total)) }
                .sortedByDescending { it.value.amount }
        }

        return Allocation(
            total = total,
            byClass = slices(CASH, { it.instrument?.type?.name ?: UNKNOWN }),
            bySector = slices(CASH, { it.instrument?.sector ?: UNKNOWN }),
            byCurrency = slices(snapshot.cash.currency.code, { it.currency.code }),
            byIssuer = slices(
                CASH,
                { issuers[it.uid] ?: it.instrument?.ticker ?: it.uid.value },
                { group -> group.map { it.instrument?.ticker ?: it.uid.value }.distinct().sorted().joinToString(", ") },
            ),
            unconverted = unconverted,
        )
    }

    /** Market value plus accrued interest in [base]; null when either part has no rate. */
    private fun valueInBase(position: Position, base: CurrencyCode, fx: Map<CurrencyCode, FxRate>): Money? {
        val marketValue = toBase(position.marketValue, base, fx) ?: return null
        val accrued = position.accruedInterest ?: return marketValue
        return toBase(accrued, base, fx)?.let { marketValue + it }
    }

    private fun toBase(money: Money, base: CurrencyCode, fx: Map<CurrencyCode, FxRate>): Money? =
        if (money.currency == base) money else fx[money.currency]?.takeIf { it.to == base }?.convert(money)
}
