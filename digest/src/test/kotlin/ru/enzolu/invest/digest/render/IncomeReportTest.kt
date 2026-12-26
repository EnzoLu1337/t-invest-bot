package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.digest.analysis.IncomeAnalysis
import ru.enzolu.invest.digest.collect.*
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.operation.OperationType.*
import ru.enzolu.invest.domain.portfolio.*
import ru.enzolu.invest.domain.time.moscowDate

class IncomeReportTest {
    private val now = Instant.parse("2026-10-01T10:00:00Z")
    private val day = now.moscowDate()
    private val stock = sberInstrument(now, "A & B").copy(uid = InstrumentUid("never-print"), ticker = "A<B")
    private val ops = InMemoryOperations()
    private val bars = InMemoryBars()
    private val snapshots = InMemorySnapshots()
    private val catalogue = InMemoryInstruments().apply { upsert(stock) }
    private val analysis = IncomeAnalysis(snapshots, ops, catalogue, bars) {
        InstrumentActions(emptyList())
    }
    private fun stored(id: Long, at: Instant = now, synced: Boolean = true): StoredAccount {
        val account = Account(id, "private", AccountKind.REAL, "Test <$id>", true)
        val snapshot = PortfolioSnapshot(id, at.moscowDate(), at, rub("250"), rub("250"), emptyList(), operationsSynced = synced)
        return StoredAccount(account, AccountSync(account, snapshot, PortfolioConsistency.check(snapshot, emptyMap()), emptyMap(), 0))
    }
    private fun row(type: OperationType, amount: String, seconds: Long, raw: String = type.name) =
        Operation("$type$seconds", 1, null, now.plusSeconds(seconds), type, "OPERATION_TYPE_$raw", OperationState.EXECUTED,
            stock.uid, if (type == BUY || type == SELL) 1.toBigDecimal() else null, null, rub(amount))
    private fun report(vararg accounts: StoredAccount, days: Long = 0) = IncomeReport(
        analysis.read(accounts.toList(), now, day.minusDays(days), day))

    @Test
    fun `a verified alternative requires two checked endpoints and a clean recomputed interval`() {
        val account = stored(1)
        val yesterday = now.minusSeconds(86400)
        val prior = stored(1, yesterday).sync!!.snapshot
        snapshots.save(prior)
        ops.saveAll(listOf(row(OTHER, "0", -100000, "UNKNOWN")))
        val html = report(account, days = 2).render(IncomePage.SUMMARY, 0).html
        html shouldContain "29.09.2026 – 01.10.2026"
        html shouldContain "/income 01.10.2026 01.10.2026"
        snapshots.save(prior.copy(operationsSynced = false))
        report(account, days = 2).render(IncomePage.SUMMARY, 0).html shouldNotContain "/income "
        snapshots.save(prior.copy(cash = rub("249"), totalValue = rub("249")))
        report(account, days = 2).render(IncomePage.SUMMARY, 0).html shouldNotContain "/income "
    }

    @Test
    fun `operations coverage and cash reconciliation are separate from missing quotes`() {
        val unsynced = report(stored(1, synced = false)).render(IncomePage.SUMMARY, 0).html
        unsynced shouldContain "синхронизация операций не подтверждена"
        val prior = stored(1, now.minusSeconds(86400)).sync!!.snapshot
        snapshots.save(prior.copy(totalValue = rub("240"), cash = rub("240")))
        val mismatch = report(stored(1)).render(IncomePage.SUMMARY, 0).html
        mismatch shouldContain "остаток денег не сходится с операциями"
        mismatch shouldNotContain "<b>Итог по операциям:"
    }

    @Test
    fun `detailed gaps include the missing mark date safe ticker affected measure and next action`() {
        ops.saveAll(listOf(row(BUY, "-100", -86400), row(SELL, "155", 0)))
        val view = report(stored(1))
        val gaps = view.render(IncomePage.GAPS, 0).html
        gaps shouldContain "30.09.2026"
        gaps shouldContain "A&lt;B"
        gaps shouldContain "Переоценка"
        gaps shouldContain "нет котировки"
        gaps shouldContain "Обновите рыночные данные"
        gaps shouldNotContain "never-print"
        view.render(IncomePage.SUMMARY, 0).html shouldContain "Известная часть · +55,00 ₽"
        view.render(IncomePage.WINNERS, 0).details shouldBe emptyList()
        view.render(IncomePage.LOSERS, 0).details shouldBe emptyList()
    }

    @Test
    fun `duplicate names keep distinct stable local references across membership changes`() {
        val first = stored(1)
        val second = stored(2).let { it.copy(account = it.account.copy(name = first.account.name)) }
        val both = analysis.read(listOf(second, first), now, day, day).accounts
        val onlySecond = analysis.read(listOf(second.copy(sync = null)), now, day, day).accounts.single()
        both.map { it.label }.distinct().size shouldBe 2
        both.map { it.accountRef }.distinct().size shouldBe 2
        onlySecond.accountRef shouldBe both.last().accountRef
        requireNotNull(onlySecond.accountRef) shouldNotContain "private"
    }

    @Test
    fun `closed stock stays visible and parent-linked commission is deducted once while account fee remains separate`() {
        val sale = row(SELL, "170", -10)
        ops.saveAll(listOf(row(BUY, "-100", -100), sale, row(DIVIDEND, "8", -4),
            row(TAX, "-1", -3, "DIVIDEND_TAX"), row(BROKER_FEE, "-2", -9).copy(parentBrokerOpId = sale.brokerOpId),
            row(OTHER, "-5", -2, "MARGIN_FEE"), row(TAX, "2", -1, "TAX_CORRECTION"), row(INPUT, "400", 0),
            row(COUPON, "9", 0).copy(accountId = 2)))
        val view = report(stored(1), stored(2), stored(3).let { it.copy(account = it.account.copy(brokerType = BrokerAccountType.DFA)) })
        val summary = view.render(IncomePage.SUMMARY, 0).html
        summary shouldContain "Test &lt;1&gt;"
        summary shouldNotContain "Test &lt;3&gt;"
        summary shouldContain "Выплаты после расходов: +2,00 ₽"
        summary shouldContain "Итог по операциям: +72,00 ₽"
        summary shouldContain "Итог: +81,00 ₽"
        summary shouldNotContain "400,00"
        val list = view.render(IncomePage.SECURITIES, 0)
        list.html shouldContain "A&lt;B"
        list.details.map { it.index } shouldBe listOf(0, 1)
        list.details.first().label.contains("A<B") shouldBe true
        view.render(IncomePage.WINNERS, 0).details.first().index shouldBe 0
        summary shouldContain "Цена на конец: снимок 01.10.2026 13:00"
        val detail = view.render(IncomePage.DETAILS, 0).html
        detail shouldContain "A &amp; B"
        detail shouldContain "+75,00 ₽"
        detail shouldContain "+75,00 %"
        detail shouldNotContain "never-print"
        view.render(IncomePage.WINNERS, 0).html shouldContain "+75,00 ₽"
        view.render(IncomePage.LOSERS, 0).html shouldNotContain "A&lt;B"
        view.render(IncomePage.DIVIDENDS, 0).html shouldContain "+8,00 ₽"
        view.render(IncomePage.COUPONS, 0).html shouldContain "+9,00 ₽"
        view.render(IncomePage.TAXES, 0).html shouldContain "Корректировки и возвраты: +2,00 ₽"
        view.render(IncomePage.FEES, 0).html shouldContain "Маржинальная плата: -5,00 ₽"
        view.render(IncomePage.EXPENSES, 0).html shouldContain "Без привязки к бумаге: -3,00 ₽"
    }

    @Test
    fun `previous month and daily pages use stored prices with no look ahead and keep period scope`() {
        ops.saveAll(listOf(row(BUY, "-100", -86400), row(SELL, "155", 0)))
        bars.saveAll(listOf(DailyBar("IMOEX", "SNDX", day.minusDays(1), 300.toBigDecimal(), QuoteUnit.POINTS, null),
            DailyBar(stock.ticker, stock.classCode, day.minusDays(1), 125.toBigDecimal(), QuoteUnit.CURRENCY, null)))
        val view = report(stored(1), days = 1)
        val months = view.render(IncomePage.MONTHS, 0).html
        months shouldContain "09.2026"
        months shouldContain "+25,00 ₽"
        months shouldContain "+30,00 ₽"
        view.render(IncomePage.DAYS, 0).html shouldContain "220,00 ₽"
        view.render(IncomePage.SUMMARY, 0).html shouldContain "Итог по операциям: +55,00 ₽"
    }

    @Test
    fun `legacy valuation needs a corroborated path and never promotes historical coverage flags`() {
        fun state(offset: Long, price: String): PortfolioSnapshot {
            val at = now.minusSeconds(offset * 86400)
            val position = Position(stock.uid, 1.toBigDecimal(), rub(price), rub(price), null, null, null)
            return PortfolioSnapshot(1, at.moscowDate(), at, rub("250") + rub(price), rub("250"), listOf(position),
                totalValueObserved = offset == 0L, cashObserved = offset == 0L, operationsSynced = offset == 0L)
        }
        val entry = stored(1).let { it.copy(sync = it.sync!!.copy(snapshot = state(0, "100"))) }
        snapshots.save(state(1, "90"))
        snapshots.save(state(2, "80"))
        snapshots.flags = ru.enzolu.invest.domain.port.SnapshotFlags(now, now)
        ops.saveAll(listOf(row(BUY, "-75", -300000)))
        val summary = report(entry, days = 1).render(IncomePage.SUMMARY, 0).html
        summary shouldContain "Итог по операциям: +20,00 ₽"
        summary shouldContain "восстановлен"
        report(entry, days = 1).render(IncomePage.DAYS, 0).html shouldContain "восстановлен"
        report(entry, days = 1).render(IncomePage.DETAILS, 0).html shouldContain "восстановлен"
        snapshots.findLatest(1)!!.operationsSynced shouldBe false
        snapshots.save(state(1, "90").copy(cash = rub("240"), totalValue = rub("330")))
        report(entry, days = 1).render(IncomePage.SUMMARY, 0).html shouldContain "нет полной оценки"
    }

    @Test
    fun `partial coverage keeps cash separate from unavailable results and never invents history`() {
        ops.saveAll(listOf(row(COUPON, "19", 0), row(SELL, "50", -1)))
        val view = report(stored(1, synced = false), stored(2).copy(sync = null))
        val html = view.render(IncomePage.SUMMARY, 0).html
        html shouldContain "купоны +19,00 ₽"
        html shouldContain "нет снимка"
        html shouldContain "не подтверждена"
        html shouldNotContain "Итог: +19,00 ₽"
        view.render(IncomePage.WINNERS, 0).html shouldNotContain "A&lt;B"
        val stale = report(stored(1, now.minusSeconds(86400))).render(IncomePage.SUMMARY, 0).html
        stale shouldContain "раньше начала периода"
        stale shouldNotContain "0,00 ₽"
        report().render(IncomePage.SUMMARY, 0).html shouldContain "Нет активных счетов"
    }

    @Test
    fun `fund distributions are a subset of dividends and never added twice`() {
        val fund = stock.copy(uid = InstrumentUid("fund"), ticker = "FUND", type = ru.enzolu.invest.domain.instrument.InstrumentType.ETF)
        catalogue.upsert(fund)
        ops.saveAll(listOf(row(DIVIDEND, "7", -4), row(DIVIDEND, "3", -3).copy(instrumentUid = fund.uid)))
        val view = report(stored(1))
        val summary = view.render(IncomePage.SUMMARY, 0).html
        summary shouldContain "Из них выплаты фондов: +3,00 ₽"
        summary shouldContain "Выплаты после расходов: +10,00 ₽"
        view.render(IncomePage.DIVIDENDS, 0).html shouldContain "FUND (фонд)"
    }
    @Test
    fun `summary distinguishes checked result from margin and unresolved expirations`() {
        val at = now.minusSeconds(86400)
        snapshots.save(PortfolioSnapshot(1, at.moscowDate(), at, rub("243"), rub("243"), emptyList(), operationsSynced = true))
        ops.saveAll(listOf(row(OTHER, "11", -3, "ACCRUING_VARMARGIN"), row(OTHER, "-4", -2, "OPTION_EXPIRATION")))
        val html = report(stored(1)).render(IncomePage.SUMMARY, 0).html
        html shouldContain "Результат по снимкам"
        html shouldContain "+7,00 ₽"
        html shouldContain "Вариационная маржа"
        html shouldContain "+11,00 ₽"
        html shouldContain "Экспирация опционов"
        html shouldContain "01.10.2026"
        html shouldNotContain "Итог по операциям: +7"
        html shouldNotContain "never-print"
    }
}
