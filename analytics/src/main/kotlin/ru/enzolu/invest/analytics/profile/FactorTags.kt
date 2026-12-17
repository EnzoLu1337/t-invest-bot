package ru.enzolu.invest.analytics.profile

import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.policy.FactorTag

object FactorTags {
    fun forSector(sector: String?): Set<FactorTag> = buildSet {
        when (sector) {
            "financial" -> addAll(setOf(FactorTag.BANKS, FactorTag.RATE_SENSITIVE))
            "real_estate" -> add(FactorTag.RATE_SENSITIVE)
            "energy" -> addAll(setOf(FactorTag.EXPORTERS, FactorTag.OIL_EXPORTERS))
            "materials" -> add(FactorTag.EXPORTERS)
        }
    }

    fun forFund(sector: String?, focus: String?): Set<FactorTag> = buildSet {
        addAll(forSector(sector))
        if (focus in setOf("fixed_income", "real_estate")) add(FactorTag.RATE_SENSITIVE)
    }

    fun of(instrument: Instrument): Set<FactorTag> = if (instrument.type == InstrumentType.ETF)
        forFund(instrument.sector, instrument.fundFocus)
    else buildSet {
        addAll(forSector(instrument.sector))
        if (instrument.type == InstrumentType.BOND) add(FactorTag.RATE_SENSITIVE)
    }
}
