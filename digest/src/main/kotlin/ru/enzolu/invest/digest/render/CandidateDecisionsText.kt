package ru.enzolu.invest.digest.render

import ru.enzolu.invest.digest.analysis.CandidateDecision
import ru.enzolu.invest.digest.analysis.CandidateDecision.Defer
import ru.enzolu.invest.digest.analysis.CandidateDecision.Watch
import ru.enzolu.invest.domain.port.Exclusion

internal fun CandidateDecision.description(): String = when (this) {
    is Watch -> "Наблюдать · " + when (this) {
        Watch.PROFIT_AND_PE -> "P/E ниже медианы сектора, за 12 месяцев есть прибыль"
        Watch.POSITIVE_SPREAD -> "доходность выше кривой ОФЗ, дюрация в пределах горизонта"
        Watch.LOWER_FEE -> "комиссия ниже медианы, оборот достаточен"
        Watch.FUND_LIQUIDITY -> "оборот достаточен, преимущество по комиссии не подтверждено"
    }
    is Defer -> "Отложить · " + when (this) {
        Defer.AMBIGUOUS -> "неоднозначный идентификатор"
        Defer.MISSING_QUOTE -> "нет актуальной сверки с биржей"
        Defer.CONTESTED -> "расходятся числа в публикациях Мосбиржи"
        Defer.MISSING_NEWS -> "нет свежей ленты Мосбиржи"
        Defer.PARTIAL_NEWS -> "лента Мосбиржи неполная"
        Defer.LOSS -> "убыток за 12 месяцев"
        Defer.NEGATIVE_EBITDA -> "отрицательная EBITDA за 12 месяцев"
        Defer.NEGATIVE_FCF -> "отрицательный свободный поток за 12 месяцев"
        Defer.ISSUER_LOSS -> "убыток в отчёте компании"
        Defer.MISSING_PROFIT -> "у брокера нет данных о прибыли за 12 месяцев"
        Defer.NO_PE_DISCOUNT -> "нет подтверждённого преимущества по P/E"
        Defer.LONG_DURATION -> "дюрация длиннее горизонта"
        Defer.NO_SPREAD -> "доходность не выше кривой ОФЗ"
        Defer.MISSING_FEE -> "неизвестна комиссия фонда"
    }
    is CandidateDecision.Excluded -> {
        val reason = when (requireNotNull(review.reason)) {
            Exclusion.NON_RUB_NOMINAL -> "номинал ${review.quote.faceUnit}"
            Exclusion.NON_RUB_SETTLEMENT -> "расчёты в ${review.quote.currency}"
            Exclusion.MATURED -> "наступило погашение"
        }
        "Исключить до ${RuFormat.date(requireNotNull(review.cooldownUntil))} · ${safeText(reason)}"
    }
}
