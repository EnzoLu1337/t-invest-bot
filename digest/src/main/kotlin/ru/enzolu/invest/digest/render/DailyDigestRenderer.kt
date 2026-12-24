package ru.enzolu.invest.digest.render

import java.time.format.DateTimeFormatter
import ru.enzolu.invest.digest.decision.label
import ru.enzolu.invest.domain.digest.ReviewKind
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.analysis.sessionPair
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.facts.highlights
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.analytics.portfolio.EventKind
import ru.enzolu.invest.digest.facts.isStaleMoexObservation
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DecisionSet
import ru.enzolu.invest.domain.digest.DigestAccount
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.InputIssue
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.port.DigestObservation

class DailyDigestRenderer {
    fun render(input: DigestInput, role: DigestRole, outcome: Commentary): List<String> {
        val sheet = input.sheet
        val lines = mutableListOf<String>()
        lines += "<b>Сводка за ${RuFormat.date(sheet.date)}</b> · ${REQUEST_TIME.format(sheet.capturedAt)} МСК"
        if (role == DigestRole.PREVIEW) {
            lines += if (input.testPreview) "<b>Тестовая сводка</b>" else "<b>Предварительная сводка</b>"
        }
        if (sheet.accounts.any { it.snapshotDate?.let { date -> date != sheet.date } == true }) {
            lines += "Показаны сохранённые снимки с исходными датами."
        }
        if (sheet.accounts.isEmpty()) lines += "Данные портфеля недоступны."
        val corporate = sheet.corporate?.let { DigestCorporateRenderer(sheet.date, it) }
        sheet.accounts.forEach { account -> renderAccount(input, account, corporate, lines) }
        renderPolicy(input, lines)
        val alerts = input.analyses.values.flatMap { it.registryRatings.values }.mapNotNull { check ->
            val rows = check.rows
            when {
                check.checkedAt > sheet.capturedAt -> null
                rows.isNullOrEmpty() || check.checkedAt.moscowDate() < sheet.date.minusDays(1) -> check
                else -> rows.filter { row ->
                    row.withdrawn || row.published == sheet.date || row.action.split(',').any { it == "DG" || it == "UP" }
                }.takeIf { it.isNotEmpty() }?.let { check.copy(rows = it) }
            }
        }
        lines += registryRatingLines(alerts, sheet.capturedAt)
        renderMarket(input, lines)
        input.reusedResearchAt?.let {
            lines += "Обзор событий на ${REQUEST_TIME.format(it)} МСК. Обновить обзор · /digest fresh"
        }
        lines += input.research.lines
        lines += input.tradeNotices.map(::escapeHtml)
        val facts = sheet.facts.associateBy { it.id }
        val reviews = input.tradeReviews.associateBy { it.uid }
        for (review in input.tradeReviews) {
            val original = input.previousRecommendations.single { it.draft.uid == review.uid }
            val status = when (review.kind) {
                ReviewKind.UNCHANGED -> "Условия подтверждены"
                ReviewKind.MODIFIED -> "Условия изменены"
                ReviewKind.CANCELLED -> "Рекомендация отменена"
            }
            lines += "<b>${escapeHtml(original.draft.code)}</b> · $status"
            if (review.kind == ReviewKind.UNCHANGED) {
                lines += expandStatement(EvidenceStatement(review.reason, review.evidence), facts)
            } else {
                original.draft.trade?.let { terms ->
                    val action = if (original.draft.action == Advice.BUY) "Покупка" else "Продажа"
                    lines += tradeLines(original.draft, "Прежние условия · $action")
                }
                lines += "Причина пересмотра · " + expandStatement(EvidenceStatement(review.reason, review.evidence), facts)
            }
        }
        for (row in input.recommendations) {
            if (row.blocks.isNotEmpty()) {
                lines += "<b>${escapeHtml(row.code)}</b> · решение отложено. " +
                    row.blocks.joinToString(". ") { blockReason(it) }
                continue
            }
            val trade = row.trade ?: continue
            val heading = reviews[row.uid]?.takeIf { it.kind == ReviewKind.MODIFIED }?.let {
                "Новые условия · ${if (row.action == Advice.BUY) "Покупка" else "Продажа"}"
            }
            lines += tradeLines(row, heading)
            lines += expandStatement(EvidenceStatement(row.reason, row.evidence), facts)
            lines += "Риск · " + expandStatement(EvidenceStatement(row.counterArgument, row.evidence), facts)
            lines += "Неопределённость · " + expandStatement(EvidenceStatement(row.uncertainty, row.evidence), facts)
            if (role == DigestRole.OFFICIAL) lines += "Основания · /why ${trade.ordinal} ${RuFormat.date(sheet.date)}"
        }
        val watches = input.recommendations.filter { it.action == Advice.WATCH && it.blocks.isEmpty() }
        if (watches.isNotEmpty()) {
            lines += "<b>Что проверить по облигациям</b>"
            for (item in watches) {
                val code = escapeHtml(boundSingleLine(item.code, LABEL_LIMIT))
                val previous = input.previousRecommendations.singleOrNull { it.draft.uid == item.uid }
                val status = when {
                    previous == null -> "Новое наблюдение"
                    previous.draft.validUntil != item.validUntil -> "Дата изменилась"
                    previous.draft.thesis != item.thesis -> "Условия изменились"
                    previous.reviewBy <= sheet.date -> "Пересмотр"
                    else -> null
                }
                lines += "<b>$code</b> · ${RuFormat.date(item.validUntil)} · Мосбиржа · ${status ?: "Без изменений"}"
                if (status == null) continue
                lines += escapeHtml(item.reason)
                lines += escapeHtml(item.counterArgument)
            }
        }
        renderRecommendationStatus(input, outcome, lines)
        renderCommentary(input, outcome, lines, role)
        lines += "Подробности: /portfolio · /market"
        return packDigestLines(lines)
    }

    private fun renderAccount(input: DigestInput, account: DigestAccount, corporate: DigestCorporateRenderer?, lines: MutableList<String>) {
        val heading = "<b>${accountLabel(account)}</b>"
        val snapshotDate = account.snapshotDate
        val snapshot = input.analyses[account.ref]?.sync?.snapshot
        if (account.type == BrokerAccountType.DFA && snapshotDate != null && snapshotDate <= input.sheet.date &&
            account.issues.isEmpty() && account.holdings.isEmpty()
        ) {
            snapshot?.noPositionsLabel()?.let { label ->
                val date = if (snapshotDate < input.sheet.date) " · последний сохранённый снимок: ${snapshotTime(account)}" else ""
                lines += "$heading · $label$date"
                return
            }
        }
        val indexed = input.sheet.facts.associateBy { it.id }
        val accountFacts = account.factIds.mapNotNull(indexed::get)
        val total = accountFacts.firstOrNull { it.metric == FactMetric.TOTAL }
        if (snapshotDate == null) {
            lines += "$heading · ${issueText(account.issues).ifEmpty { "Снимок портфеля недоступен." }}"
            corporate?.upcoming(account.ref, lines)
            return
        } else {
            val label = if (snapshotDate == input.sheet.date) "Снимок" else "Последний сохранённый снимок"
            lines += "$heading · $label: ${snapshotTime(account)}"
            if (account.type != BrokerAccountType.DFA) {
                val cash = accountFacts.firstOrNull { it.metric == FactMetric.CASH }
                val share = accountFacts.find { it.metric == FactMetric.CASH_SHARE }?.let { " (${formatValue(it)})" }.orEmpty()
                lines += "Всего: ${total?.let(::formatValue) ?: "нет данных"} · деньги: ${cash?.let(::formatValue) ?: "нет данных"}$share"
                if (snapshotDate == input.sheet.date && snapshot != null) renderAnalysis(input, account, corporate, lines)
            }
        }
        corporate?.upcoming(account.ref, lines)

        val base = (total?.value as? FactValue.Decimal)?.currency ?: snapshot?.totalValue?.currency
        account.holdings.filter { holding ->
            holding.instrumentRef == null || holding.displayValue == null ||
                holding.displayAccrued?.let { it.currency != holding.displayValue?.currency } == true
        }.sortedByDescending { holding ->
            val value = holding.displayValue?.takeIf { it.currency == base } ?: return@sortedByDescending null
            val accrued = holding.displayAccrued?.takeIf { it.currency == base }
            if (accrued == null) value.amount else (value + accrued).amount
        }.forEach { holding ->
            val holdingFacts = holding.factIds.mapNotNull(indexed::get)
            val quantity = holdingFacts.firstOrNull { it.metric == FactMetric.QUANTITY }
            val label = holding.instrumentRef?.let { ref ->
                input.sheet.instruments.firstOrNull { it.ref == ref }?.let { "${it.code} ${it.label}" }
            } ?: holding.label
            val safeLabel = escapeHtml(boundSingleLine(label, LABEL_LIMIT))
            val values = listOfNotNull(
                quantity?.let { "${formatValue(it)} шт" },
                holding.displayValue?.let(RuFormat::money) ?: "стоимость: нет данных".takeIf { quantity != null },
                holding.displayAccrued?.let { "НКД ${RuFormat.money(it)}" },
            )
            lines += "• $safeLabel" + if (values.isEmpty()) " · нет данных" else " · ${values.joinToString(" · ")}"
        }
        account.issues.filterNot { it in setOf(InputIssue.STALE_PORTFOLIO, InputIssue.NO_CURRENT_HOLDINGS, InputIssue.PARTIAL_POLICY) }
            .sortedBy(Enum<*>::name).forEach { lines += issueLabel(it) }
    }

    private fun renderAnalysis(input: DigestInput, account: DigestAccount, corporate: DigestCorporateRenderer?, lines: MutableList<String>) {
        val analysis = input.analyses.getValue(account.ref)
        val facts = input.sheet.facts.filter { it.accountRef == account.ref && !it.metric.localOnly }
        fun fact(metric: FactMetric) = facts.firstOrNull { it.metric == metric }
        fun signed(fact: Fact): String {
            val value = fact.value as FactValue.Decimal
            return RuFormat.signedMoney(Money(value.amount, requireNotNull(value.currency)))
        }
        fun code(fact: Fact): String {
            val ticker = input.sheet.instruments.firstOrNull { it.ref == fact.instrumentRef }?.code
            return escapeHtml(boundSingleLine(ticker ?: "неизвестный инструмент", LABEL_LIMIT))
        }
        if (fact(FactMetric.COMPARISON_FROM) != null && fact(FactMetric.VALUE_CHANGE) != null) {
            lines += performanceLines(analysis)
        } else {
            lines += "Нет сопоставимого снимка. Недостаточно данных для TWR."
        }
        val highlights = facts.highlights()
        fun moves(metric: FactMetric) = facts.filter { it.id in highlights && it.metric == metric }
            .filter { (it.value as FactValue.Decimal).amount.signum() != 0 }
            .sortedByDescending { (it.value as FactValue.Decimal).amount.abs() }
        val contributions = moves(FactMetric.PRICE_CONTRIBUTION)
        if (contributions.isNotEmpty()) {
            lines += "Между снимками, вклад цены: " + contributions.joinToString(" · ") { "${code(it)} ${signed(it)}" }
        }
        val changes = moves(FactMetric.CLOSE_CHANGE)
        if (changes.isNotEmpty()) {
            val start = requireNotNull(fact(FactMetric.CLOSE_FROM))
            lines += "Закрытия MOEX ${formatValue(start)} → ${RuFormat.date(changes.first().date)}: " +
                changes.joinToString(" · ") { "${code(it)} ${RuFormat.change(Ratio((it.value as FactValue.Decimal).amount))}" }
            corporate?.afterMoves(account.ref, changes.map(Fact::id), lines)
        }
        val expected = MarketCalendar.expectedCloseDate(input.sheet.capturedAt)
        val gaps = analysis.positions.filter { it.position.quantity.signum() != 0 && it.series != null && it.sessionPair(expected) == null }
        if (gaps.isNotEmpty()) {
            val labels = PolicyDeviationText(analysis)
            lines += "Нет пары закрытий MOEX: " + gaps.joinToString(limit = 5, truncated = "…") {
                labels.instrumentLabel(it.position.instrumentUid)
            }
        }
        val bonds = analysis.positions.filter { it.bond != null && it.position.quantity.signum() != 0 }
        if (bonds.isNotEmpty()) {
            val scenario = fact(FactMetric.RATE_UP_1PP)
            lines += if (scenario == null) "Процентный риск: нет данных по всем облигациям."
                else "Ставки +1 п.п.: ${signed(scenario)} по облигациям (оценка)"
            if (bonds.any { it.bond?.schedule == null }) lines += "Календарь выплат неполный: нет свежего графика."
        }
        val events = facts.filter { it.metric == FactMetric.EVENT_DATE }.sortedBy { (it.value as FactValue.Day).date }
        if (events.isNotEmpty()) {
            lines += "<b>Ближайшие 14 дней по графику</b>"
            for (event in events) {
                val kind = EventKind.valueOf(requireNotNull(event.dimension))
                val payment = facts.find { it.metric == FactMetric.EVENT_AMOUNT && event.id in it.inputs }
                val amount = payment?.let { " ${formatValue(it)}" } ?: if (kind == EventKind.OFFER) "" else " · сумма неизвестна"
                lines += "${formatValue(event)} ${Labels.event(kind)} ${code(event)}$amount"
            }
        }
    }

    private fun renderPolicy(input: DigestInput, lines: MutableList<String>) {
        val status = input.sheet.policyStatus
        lines += when {
            InputIssue.MISSING_POLICY in input.sheet.issues || InputIssue.INVALID_POLICY in input.sheet.issues || status == null ->
                "<b>Политика недоступна</b>"
            status == PolicyStatus.DRAFT -> "<b>Черновик политики</b>"
            else -> "<b>Политика утверждена</b>"
        }
        input.sheet.accounts.forEach { account ->
            val analysis = input.analyses[account.ref] ?: return@forEach
            val view = analysis.policy ?: return@forEach
            if (view.deviations.isEmpty() && view.unvalued.isEmpty() && view.cashValued) return@forEach
            lines += "<b>${accountLabel(account)} · ${snapshotTime(account)}</b>"
            val text = PolicyDeviationText(analysis)
            view.deviations.map(text::render).distinct().forEach { lines += it }
            view.unvalued.chunked(6).forEach { group ->
                lines += "Без оценки: " + group.joinToString(", ", transform = text::instrumentLabel)
            }
        }
        if (input.sheet.issues.any { it in POLICY_INCOMPLETE_ISSUES } ||
            input.sheet.accounts.any { it.issues.any { issue -> issue in POLICY_INCOMPLETE_ISSUES } }
        ) lines += "Проверки неполные."
    }

    private fun accountLabel(account: DigestAccount): String =
        "${accountType(account.type)} (${escapeHtml(boundSingleLine(account.ref, LABEL_LIMIT))})"

    private fun snapshotTime(account: DigestAccount): String =
        account.takenAt?.let { "${REQUEST_TIME.format(it)} МСК" }
            ?: account.snapshotDate?.let(RuFormat::date) ?: "дата недоступна"

    private fun tenor(metric: FactMetric, dimension: String?) =
        if (metric == FactMetric.CURVE_YIELD) dimension?.toBigDecimalOrNull() else null

    private fun renderMarket(input: DigestInput, lines: MutableList<String>) {
        val marketFacts = input.sheet.facts.filter { fact ->
            fact.metric != FactMetric.EFFECTIVE_DATE && fact.accountRef == null && fact.date <= input.sheet.date &&
                fact.source in MARKET_SOURCES
        }
        val expectedClose = MarketCalendar.expectedCloseDate(input.sheet.capturedAt)
        val fxDates = marketFacts.filter { it.metric == FactMetric.FX }.map { it.date }.distinct().sorted()
        if (fxDates.isNotEmpty()) lines += "Курсы ЦБ: ${fxDates.joinToString(transform = RuFormat::date)}"
        if (marketFacts.isEmpty()) {
            lines += "Рыночные данные недоступны."
            if (input.sheet.marketGaps.all { it.issue == InputIssue.NO_MARKET_OBSERVATION }) return
        }
        marketFacts.filter { it.metric == FactMetric.KEY_RATE || it.isStaleMoexObservation(input.sheet.date, expectedClose) }
            .sortedWith(compareBy({ it.source.name }, { it.metric.name }, { tenor(it.metric, it.dimension) },
            { it.dimension.orEmpty() }, { it.date }))
            .forEach { fact ->
                val key = escapeHtml(boundSingleLine(marketLabel(fact), LABEL_LIMIT))
                val age = if (fact.isStaleMoexObservation(input.sheet.date, expectedClose)) " · данные устарели" else ""
                lines += "$key: ${formatValue(fact)} · ${RuFormat.date(fact.date)}$age"
            }
        input.sheet.marketGaps.sortedWith(compareBy({ it.metric.name }, { tenor(it.metric, it.dimension) },
            { it.dimension.orEmpty() }, { it.issue.name }))
            .forEach { gap ->
                val dimension = gap.dimension?.let { " ${escapeHtml(boundSingleLine(it, LABEL_LIMIT))}" }.orEmpty()
                lines += "Нет рыночных данных: ${escapeHtml(marketMetricLabel(gap.metric))}$dimension (${issueLabel(gap.issue)})."
            }
    }

    private fun renderCommentary(input: DigestInput, outcome: Commentary, lines: MutableList<String>, role: DigestRole) {
        lines += "<b>Комментарий модели</b>"
        when (outcome) {
            is Commentary.Absent -> lines += fallbackText(outcome.reason, input.sheet.issues)
            is Commentary.Valid -> renderDecision(input, outcome.value, lines, role)
        }
    }

    private fun renderRecommendationStatus(input: DigestInput, outcome: Commentary, lines: MutableList<String>) {
        val hasRecommendation = input.tradeReviews.isNotEmpty() || input.recommendations.any { it.blocks.isEmpty() }
        if (hasRecommendation) return

        lines += "<b>Рекомендации</b>"
        when {
            input.recommendations.any { it.blocks.isNotEmpty() } ->
                lines += "Новые рекомендации отложены: проверки данных не завершены."
            outcome is Commentary.Absent ->
                lines += "Рекомендации не сформированы: комментарий модели недоступен."
            else -> {
                lines += "Новых проверенных рекомендаций нет."
                lines += "Для отдельной проверки кандидатов используйте /review news candidates."
            }
        }
    }

    private fun renderDecision(input: DigestInput, decision: DecisionSet, lines: MutableList<String>, role: DigestRole) {
        val factsById = input.sheet.facts.associateBy { it.id }
        decision.headline.forEach { statement -> lines += expandStatement(statement, factsById) }
        if (decision.changes.isNotEmpty()) {
            lines += "<b>Изменения</b>"
            decision.changes.forEach { statement -> lines += expandStatement(statement, factsById) }
        }
        if (decision.watch.isNotEmpty()) {
            lines += "<b>На что смотреть</b>"
            decision.watch.forEachIndexed { index, entry ->
                val code = input.sheet.instruments.firstOrNull { it.ref == entry.instrumentRef }?.code
                val instrument = escapeHtml(boundSingleLine(code ?: entry.instrumentRef, LABEL_LIMIT))
                val link = if (role == DigestRole.OFFICIAL) " · /why ${index + 1} ${RuFormat.date(input.sheet.date)}" else ""
                lines += "<b>$instrument</b>$link"
                lines += "Причина: ${expandStatement(entry.reason, factsById)}"
                lines += "Контраргумент: ${expandStatement(entry.counterArgument, factsById)}"
                lines += "Неопределённость: ${expandStatement(entry.uncertainty, factsById)}"
            }
        }
    }

    private fun blockReason(reason: String) = when (reason) {
        "DUPLICATE" -> "Несколько предложений по одной бумаге"
        "PRICE" -> "Нет подтверждённой цены или индекса для сравнения"
        "SIZE" -> "Неверное количество лотов"
        "BUDGET" -> "Сумма с комиссией превышает бюджет"
        "EXPIRED" -> "Срок истёк"
        "COUNTERARGUMENT" -> "Нет контраргумента"
        "VALUATION" -> "Нет подтверждённой оценки привлекательности цены"
        "CONFIDENCE" -> "Недостаточная уверенность"
        "BUY_INTERVAL" -> "Недавно уже была покупка"
        "CATALYST" -> "Не выполнены условия покупки перед событием"
        "AVERAGING" -> "Не подтверждены условия усреднения"
        "POLICY" -> "Ограничения портфеля или недостаток лотов"
        "EVENT" -> "Условие по дивидендам не подтверждено или несовместимо с условиями входа"
        "REVIEW" -> "Нет совпадения с прежними условиями или свежего обоснования пересмотра"
        "REPEAT" -> "По прошлой рекомендации уже была покупка, для повтора нужно новое основание"
        "ACTIVE" -> "По бумаге уже есть рекомендация, повтор исключён"
        "ACCOUNT" -> "Состояние счёта или история операций не подтверждены"
        else -> "Недостаточно подтверждённых оснований"
    }

    private fun tradeLines(row: RecommendationDraft, heading: String? = null): List<String> = buildList {
        val terms = requireNotNull(row.trade)
        val buy = row.action == Advice.BUY
        fun rub(amount: java.math.BigDecimal) = RuFormat.money(Money(amount, CurrencyCode.RUB))
        val action = if (buy) "Покупка" else "Продажа"
        val mark = if (terms.draft) " · по черновику политики" else ""
        val reduced = if (terms.lots < terms.requestedLots) " (снижено с ${terms.requestedLots})" else ""
        val accrued = if (terms.bond) " с НКД" else ""
        add("<b>${heading ?: action} · ${escapeHtml(row.code)}$mark</b>")
        add("Счёт ${escapeHtml(terms.accountRef)} · ${terms.lots} лот.$reduced по ${terms.lotSize} шт. · до ${RuFormat.date(row.validUntil)}")
        add("Цена снимка$accrued · ${rub(terms.referenceRub)} за шт. · ${REQUEST_TIME.format(terms.referenceAt)} МСК")
        terms.onEvent?.let { add("Вход, если брокер подтвердит ${it.label()}") }
        terms.invalidateOn?.let { add("Отмена, если брокер подтвердит ${it.label()}") }
        terms.levels?.let { levels ->
            fun price(value: java.math.BigDecimal) = value.stripTrailingZeros().toPlainString().replace('.', ',')
            levels.min?.let {
                add("Вход в диапазоне ${price(it)}–${price(requireNotNull(levels.max))} ₽ за шт. · основная сессия")
                add("Расчёт по " + (if (buy) "верхней" else "нижней") + " границе")
            }
            levels.below?.let { add("Отмена при цене ${price(it)} ₽ и ниже") }
            levels.above?.let { add("Отмена при цене ${price(it)} ₽ и выше") }
        }
        add((if (buy) "Затраты" else "Поступление") + " с учётом комиссии · ${rub(terms.amountRub)}")
        add("Лимит · ${rub(terms.maxBudgetRub)} · деньги после всего плана по счёту · ${rub(terms.cashAfterRub)}")
    }

    fun explain(item: DigestObservation): String = buildString {
        val facts = item.facts.associateBy { it.id }
        appendLine("<b>${escapeHtml(boundSingleLine(item.code, LABEL_LIMIT))} · ${RuFormat.date(item.date)}</b>")
        val row = item.recommendation
        if (row == null) appendLine("Наблюдение из официальной сводки. Сделка не предлагалась.")
        else {
            val heading = item.reviewKind?.takeIf { it == ReviewKind.MODIFIED }?.let {
                "Новые условия · ${if (row.action == Advice.BUY) "Покупка" else "Продажа"}"
            }
            tradeLines(row, heading).forEach { appendLine(it) }
            val trade = requireNotNull(row.trade)
            item.previousRecommendation?.let { previous ->
                previous.trade?.let {
                    val action = if (previous.action == Advice.BUY) "Покупка" else "Продажа"
                    tradeLines(previous, "Прежние условия · $action").forEach { appendLine(it) }
                }
            }
            item.reviewKind?.takeIf { it != ReviewKind.UNCHANGED }?.let { kind ->
                appendLine("Пересмотр · ${if (kind == ReviewKind.MODIFIED) "условия изменены" else "рекомендация отменена"}")
                item.reviewReason?.let { appendLine("Причина пересмотра · ${expandStatement(it, facts)}") }
            }
            appendLine("Горизонт · ${row.thesis.horizonDays} дн. · ${escapeHtml(trade.benchmark)} · ${RuFormat.number(trade.benchmarkValue, 2)}")
            appendLine("Тезис · " + expandStatement(EvidenceStatement(row.thesis.businessView, row.evidence), facts))
            row.thesis.valuationView?.let { appendLine("Оценка · " + expandStatement(EvidenceStatement(it, row.evidence), facts)) }
        }
        item.previousDate?.let { appendLine("Предыдущее наблюдение · ${RuFormat.date(it)}") }
        appendLine()
        fun statement(label: String, value: ru.enzolu.invest.domain.digest.EvidenceStatement) {
            appendLine("<b>$label</b> · ${expandStatement(value, facts)}")
            appendLine(value.evidence.joinToString(", ") { escapeHtml(it) })
        }
        statement("Причина", item.entry.reason)
        statement("Контраргумент", item.entry.counterArgument)
        statement("Неопределённость", item.entry.uncertainty)
        appendLine()
        appendLine("<b>Основания на дату выпуска</b>")
        for (fact in item.facts.take(40)) {
            val label = when (fact.metric) {
                FactMetric.BOND_YIELD -> "Доходность выпуска на Мосбирже"
                FactMetric.MARKET_VALUE -> "Стоимость позиции"
                FactMetric.TOTAL -> "Портфель"
                FactMetric.CASH -> "Деньги"
                FactMetric.QUANTITY -> "Количество"
                FactMetric.CLOSE_CHANGE -> "Изменение цены закрытия"
                FactMetric.PRICE_CONTRIBUTION -> "Вклад цены"
                FactMetric.CURRENT_DRAWDOWN -> "Текущая просадка"
                FactMetric.MAX_DRAWDOWN -> "Максимальная просадка"
                FactMetric.CASH_SHARE -> "Доля денег"
                FactMetric.EVENT_DATE -> "Дата события"
                FactMetric.EVENT_AMOUNT -> "Сумма выплаты"
                FactMetric.PE_RATIO -> "P/E T-Invest"
                FactMetric.DIVIDEND_YIELD -> "Дивидендная доходность T-Invest"
                FactMetric.CONSENSUS_TARGET_PRICE -> "Целевая цена консенсуса (оценка)"
                FactMetric.CONSENSUS_TARGET_LOW -> "Нижняя цель консенсуса (оценка)"
                FactMetric.CONSENSUS_TARGET_HIGH -> "Верхняя цель консенсуса (оценка)"
                FactMetric.CONSENSUS_BUY_COUNT -> "Покупать по консенсусу (оценка)"
                FactMetric.CONSENSUS_HOLD_COUNT -> "Держать по консенсусу (оценка)"
                FactMetric.CONSENSUS_SELL_COUNT -> "Продавать по консенсусу (оценка)"
                FactMetric.CONSENSUS_RECOMMENDATION -> "Рекомендация консенсуса (код, оценка)"
                FactMetric.INDEX_CLOSE, FactMetric.KEY_RATE, FactMetric.FX, FactMetric.CURVE_YIELD -> marketLabel(fact)
                else -> fact.metric.name
            }
            appendLine("${escapeHtml(fact.id)} · ${escapeHtml(boundSingleLine(label, LABEL_LIMIT))} · ${formatValue(fact)}")
            appendLine("${sourceLabel(fact.source)} · ${RuFormat.date(fact.date)}")
            fact.formula?.let { formula ->
                appendLine(escapeHtml(boundSingleLine("$formula · ${fact.inputs.joinToString()}", 240)))
            }
        }
        if (item.facts.size > 40) appendLine("Показаны первые 40 фактов из ${item.facts.size}.")
        append("Ссылки на факты проверены при выпуске. Вывод модели может быть ошибочным.")
    }

    private fun expandStatement(statement: ru.enzolu.invest.domain.digest.EvidenceStatement, facts: Map<String, Fact>): String {
        val references = FACT_REFERENCE.findAll(statement.text).toList()
        val expanded = buildString(statement.text.length) {
            var cursor = 0
            references.forEachIndexed { index, match ->
                append(statement.text, cursor, match.range.first)
                if (index > 0 && match.range.first == references[index - 1].range.last + 1) append(" · ")
                val id = match.value.substring(1, match.value.length - 1)
                append(facts[id]?.let(::formatValue) ?: "нет данных")
                cursor = match.range.last + 1
            }
            append(statement.text, cursor, statement.text.length)
        }
        return safeMarkup(boundSingleLine(localizeTechnicalMetricNames(expanded), STATEMENT_LIMIT + 1))
    }

    private fun localizeTechnicalMetricNames(text: String): String = text
        .replace("FLOW_ADJUSTED_CHANGE", "изменение стоимости без переводов")
        .replace("VALUE_CHANGE", "изменение стоимости")
        .replace("NET_EXTERNAL_FLOW", "чистый поток переводов")

    private fun safeMarkup(value: String): String {
        val escaped = escapeHtml(value)
        if (escaped.length <= 3900) return escaped
        var end = 3900
        while (end > 0 && escaped[end - 1] == '&') end--
        val entityStart = escaped.lastIndexOf('&', end - 1)
        if (entityStart >= 0 && escaped.indexOf(';', entityStart).let { it < 0 || it >= end }) end = entityStart
        if (end > 0 && Character.isHighSurrogate(escaped[end - 1])) end--
        return escaped.substring(0, end) + "…"
    }

    private fun formatValue(fact: Fact): String = when (val value = fact.value) {
        is FactValue.Day -> RuFormat.date(value.date)
        is FactValue.Decimal -> when (value.unit) {
            FactUnit.MONEY -> RuFormat.money(Money(value.amount, requireNotNull(value.currency)))
            FactUnit.RUB_PER_UNIT -> "${RuFormat.number(value.amount, 4)} ₽ за ${value.currency}"
            FactUnit.PIECES -> RuFormat.quantity(value.amount)
            FactUnit.POINTS -> RuFormat.number(value.amount, 2)
            FactUnit.PERCENT -> RuFormat.percentValue(value.amount)
            FactUnit.PERCENT_POINTS -> RuFormat.pp(Pp(value.amount))
            FactUnit.RATIO -> when (fact.metric) {
                FactMetric.TWR, FactMetric.MCFTR_RETURN, FactMetric.POLICY_RETURN,
                FactMetric.CURRENT_DRAWDOWN, FactMetric.MAX_DRAWDOWN -> RuFormat.performance(Ratio(value.amount))
                FactMetric.PE_RATIO -> RuFormat.number(value.amount, 2)
                FactMetric.DIVIDEND_YIELD -> RuFormat.percentValue(value.amount)
                else -> RuFormat.percent(Ratio(value.amount))
            }
            FactUnit.YEARS -> RuFormat.number(value.amount, 2)
            FactUnit.DATE -> error("Decimal date facts are forbidden")
        }
    }

    private fun marketLabel(fact: Fact): String = when (fact.metric) {
        FactMetric.INDEX_CLOSE -> "Индекс ${fact.dimension ?: "MOEX"}"
        FactMetric.KEY_RATE -> "Ключевая ставка"
        FactMetric.FX -> "Курс ${fact.dimension.orEmpty()}"
        FactMetric.CURVE_YIELD -> "Кривая ОФЗ ${fact.dimension.orEmpty()} г."
        else -> "${sourceLabel(fact.source)} ${fact.metric.name.lowercase()}${fact.dimension?.let { " $it" }.orEmpty()}"
    }

    private fun marketMetricLabel(metric: FactMetric): String = when (metric) {
        FactMetric.INDEX_CLOSE -> "индекс"
        FactMetric.KEY_RATE -> "ключевая ставка"
        FactMetric.FX -> "курс ЦБ"
        FactMetric.CURVE_YIELD -> "кривая ОФЗ"
        else -> metric.name.lowercase()
    }

    private fun sourceLabel(source: FactSource): String = when (source) {
        FactSource.TINVEST -> "T-Invest"
        FactSource.MOEX_ISS -> "MOEX"
        FactSource.CBR -> "ЦБ"
        FactSource.POLICY -> "политика"
        FactSource.CALC -> "расчёт"
    }

    private fun accountType(type: BrokerAccountType): String = when (type) {
        BrokerAccountType.BROKERAGE -> "Брокерский счёт"
        BrokerAccountType.IIS -> "ИИС"
        BrokerAccountType.INVEST_BOX -> "Инвесткопилка"
        BrokerAccountType.DFA -> "ЦФА"
        BrokerAccountType.OTHER -> "Другой счёт"
    }

    private fun fallbackText(reason: NoCommentary, issues: Set<InputIssue>): String = when (reason) {
        NoCommentary.DISABLED -> "Комментарий модели отключён."
        NoCommentary.DATA_OR_POLICY -> skippedCommentaryText(issues)
        NoCommentary.INPUT_TOO_LARGE -> "Комментарий модели пропущен: объём данных превышает допустимый предел."
        NoCommentary.PROVIDER_FAILED -> "Не удалось получить комментарий модели."
        NoCommentary.TIMEOUT -> "Комментарий модели недоступен: истекло время ожидания."
        NoCommentary.NETWORK_ERROR -> "Комментарий модели недоступен: ошибка соединения."
        NoCommentary.DAILY_LIMIT -> "Комментарий пропущен. Исчерпан суточный лимит запросов ИИ. Подробности в /cost."
        NoCommentary.LEDGER_UNAVAILABLE -> "Комментарий пропущен. Сейчас учёт запросов недоступен."
        NoCommentary.RATE_LIMITED -> "Комментарий модели недоступен: сервис ограничил частоту запросов."
        NoCommentary.SERVER_ERROR -> "Комментарий модели недоступен: ошибка на стороне сервиса."
        NoCommentary.HTTP_ERROR -> "Комментарий модели недоступен: ошибка HTTP. Подробности в /digest debug."
        NoCommentary.RESPONSE_TOO_LARGE -> "Комментарий модели отклонён: слишком большой ответ."
        NoCommentary.INVALID_ENVELOPE -> "Комментарий модели отклонён: неожиданный формат ответа сервиса."
        NoCommentary.INVALID_RESPONSE -> "Комментарий модели отклонён: ответ не прошёл проверку формата."
        NoCommentary.VALIDATION_FAILED -> "Комментарий модели не прошёл проверку содержания и ссылок на факты."
    }

    private fun boundSingleLine(value: String, maxUnits: Int): String {
        val singleLine = buildString(value.length) {
            value.forEach { character ->
                if (character == '\n' || character == '\r' || Character.getType(character) == Character.CONTROL.toInt()) append(' ')
                else append(character)
            }
        }.trim()
        if (singleLine.length <= maxUnits) return singleLine
        var end = maxUnits
        if (end > 0 && Character.isHighSurrogate(singleLine[end - 1])) end--
        return singleLine.substring(0, end) + "…"
    }

    private companion object {
        const val LABEL_LIMIT = 96
        val MARKET_SOURCES = setOf(FactSource.MOEX_ISS, FactSource.CBR)
        const val STATEMENT_LIMIT = 700
        val REQUEST_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
        val FACT_REFERENCE = Regex("\\[F[1-9][0-9]*]")
        val POLICY_INCOMPLETE_ISSUES = setOf(
            InputIssue.PARTIAL_POLICY, InputIssue.UNRESOLVED_HOLDING, InputIssue.MISSING_HOLDING_PRICE,
            InputIssue.CONSISTENCY, InputIssue.MISSING_POLICY, InputIssue.INVALID_POLICY, InputIssue.INVALID_OVERRIDES,
        )
    }
}

private fun issueText(issues: Set<InputIssue>): String = issues.sortedBy { it.name }.joinToString("; ") { issueLabel(it) }

private fun issueLabel(issue: InputIssue): String = when (issue) {
    InputIssue.MISSING_PORTFOLIO -> "Снимок портфеля недоступен"
    InputIssue.STALE_PORTFOLIO -> "Нет актуального снимка портфеля для комментария"
    InputIssue.FUTURE_PORTFOLIO -> "Снимок портфеля недоступен: дата снимка некорректна"
    InputIssue.MISSING_TOTAL -> "Нет данных об общей стоимости портфеля"
    InputIssue.MISSING_CASH -> "Нет данных об остатке денег"
    InputIssue.UNRESOLVED_HOLDING -> "Есть позиция без найденного инструмента"
    InputIssue.MISSING_HOLDING_PRICE -> "Не указана цена позиции"
    InputIssue.CONSISTENCY -> "Есть расхождение в данных портфеля"
    InputIssue.PARTIAL_POLICY -> "Проверки неполные"
    InputIssue.NO_CURRENT_HOLDINGS -> "Нет текущих позиций для комментария"
    InputIssue.NO_MARKET_OBSERVATION -> "наблюдение отсутствует"
    InputIssue.FUTURE_MARKET_OBSERVATION -> "будущая дата наблюдения исключена"
    InputIssue.MISSING_POLICY -> "Политика недоступна"
    InputIssue.INVALID_POLICY -> "Политика некорректна"
    InputIssue.INVALID_OVERRIDES -> "Переопределения профиля некорректны"
}

internal fun skippedCommentaryText(issues: Set<InputIssue>): String {
    val blocking = issues - setOf(InputIssue.NO_MARKET_OBSERVATION, InputIssue.FUTURE_MARKET_OBSERVATION)
    val cause = issueText(blocking).ifEmpty { "Комментарий модели недоступен для этих данных или политики" }
    val hint = if (InputIssue.STALE_PORTFOLIO in blocking || InputIssue.MISSING_PORTFOLIO in blocking)
        " Обновите снимок через /portfolio, затем запросите /digest." else ""
    return "$cause. Запрос к модели не отправлялся.$hint"
}

internal fun packDigestLines(lines: List<String>): List<String> = buildList {
    val part = StringBuilder()
    for (line in lines) {
        require(line.length <= 4096 && '\n' !in line)
        if (part.isNotEmpty() && part.length + 1 + line.length > 4096) {
            add(part.toString())
            part.setLength(0)
        }
        if (part.isNotEmpty()) part.append('\n')
        part.append(line)
    }
    if (part.isNotEmpty()) add(part.toString())
}
