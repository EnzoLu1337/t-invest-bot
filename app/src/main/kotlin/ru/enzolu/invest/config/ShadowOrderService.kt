package ru.enzolu.invest.config

import java.time.Clock
import java.time.LocalDate
import org.slf4j.LoggerFactory
import ru.enzolu.invest.analytics.evaluation.ShadowOrderExecutor
import ru.enzolu.invest.analytics.evaluation.ShadowOrderPlan
import ru.enzolu.invest.analytics.evaluation.ShadowOrderPlanner
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.SandboxAccountReader
import ru.enzolu.invest.domain.port.RecommendationHistory
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.Account

data class AutomaticShadowRun(
    val submitted: Int,
    val skipped: Int,
    val reconciled: Int,
    val reason: String? = null,
)

/** Owner-private sandbox workflow. The bean exists only when sandbox trading is explicitly enabled. */
class ShadowOrderService(
    private val accounts: AccountRepository,
    private val history: RecommendationHistory,
    private val orders: ShadowOrderRepository,
    private val executor: ShadowOrderExecutor,
    private val clock: Clock,
    private val sandboxAccounts: SandboxAccountReader,
) {
    fun run(rawArgs: String): String {
        val args = rawArgs.trim().split(Regex("\\s+")).filter(String::isNotBlank)
        return when {
            args.isEmpty() || args == listOf("status") -> status()
            args == listOf("import") -> importAccounts()
            args == listOf("reconcile") -> reconcile()
            args.size == 2 && args[0].equals("submit", ignoreCase = true) -> submit(args[1])
            else -> USAGE
        }
    }

    /** Submits only today's delivered, locally validated AI trade recommendations. */
    fun automatic(): AutomaticShadowRun {
        val today = clock.instant().atZone(MOSCOW).toLocalDate()
        val accountList = accounts.findAllActive().filter { it.kind == AccountKind.SANDBOX_SHADOW }
        if (accountList.isEmpty()) return AutomaticShadowRun(0, 0, 0, "NO_ACCOUNT")
        if (accountList.size > 1) return AutomaticShadowRun(0, 0, 0, "MULTIPLE_ACCOUNTS")
        val account = accountList.single()
        val reconciled = try {
            executor.reconcile(account, today.minusDays(30), today)
        } catch (e: Exception) {
            logger.warn("Automatic sandbox reconciliation failed ({})", e.javaClass.simpleName)
            0
        }
        val existing = orders.find(today.minusDays(365), today).mapTo(hashSetOf()) { it.idempotencyKey }
        var submitted = 0
        var skipped = 0
        history.unsettled(today)
            .filter { recommendation ->
                recommendation.deliveredAt?.atZone(MOSCOW)?.toLocalDate() == today &&
                    recommendation.draft.validUntil >= today
            }
            .forEach { recommendation ->
                when (val plan = ShadowOrderPlanner.plan(recommendation, account, existing)) {
                    is ShadowOrderPlan.Rejected -> skipped++
                    is ShadowOrderPlan.Accepted -> try {
                        executor.submit(account, plan.intent)
                        existing += plan.intent.idempotencyKey
                        submitted++
                    } catch (e: Exception) {
                        skipped++
                        logger.warn("Automatic sandbox submission failed ({})", e.javaClass.simpleName)
                    }
                }
            }
        return AutomaticShadowRun(submitted, skipped, reconciled)
    }

    private fun importAccounts(): String {
        val remote = sandboxAccounts.accounts()
        val remoteIds = remote.mapTo(hashSetOf()) { it.brokerAccountId }
        accounts.findAllActive()
            .filter { it.kind == AccountKind.SANDBOX_SHADOW && it.brokerAccountId !in remoteIds }
            .forEach { accounts.upsert(it.copy(active = false)) }
        remote.forEach { account ->
            accounts.upsert(
                Account(
                    id = null,
                    brokerAccountId = account.brokerAccountId,
                    kind = AccountKind.SANDBOX_SHADOW,
                    name = account.name,
                    active = true,
                    brokerType = account.type,
                ),
            )
        }
        return "Импортировано sandbox-счетов: ${remote.size}."
    }

    private fun status(): String {
        val today = clock.instant().atZone(MOSCOW).toLocalDate()
        val rows = orders.find(today.minusDays(30), today)
        val counts = ShadowOrderStatus.entries.joinToString(", ") { status ->
            "${status.name.lowercase()}=${rows.count { it.status == status }}"
        }
        return "<b>Shadow</b>\nЗа последние 30 дней: $counts\nИсполнитель включён явно через TINVEST_SANDBOX_ENABLED."
    }

    private fun reconcile(): String {
        val accountList = accounts.findAllActive().filter { it.kind == AccountKind.SANDBOX_SHADOW }
        if (accountList.isEmpty()) return "Нет активного sandbox-счёта."
        val today = clock.instant().atZone(MOSCOW).toLocalDate()
        val count = accountList.sumOf { executor.reconcile(it, today.minusDays(30), today) }
        return "Сверка sandbox завершена. Обновлено заявок: $count."
    }

    private fun submit(code: String): String {
        val accountList = accounts.findAllActive().filter { it.kind == AccountKind.SANDBOX_SHADOW }
        if (accountList.isEmpty()) return "Нет активного sandbox-счёта."
        if (accountList.size > 1) return "Найдено несколько активных sandbox-счетов. Операция остановлена."
        val account = accountList.single()
        val today = clock.instant().atZone(MOSCOW).toLocalDate()
        val recommendations = history.unsettled(today)
            .filter { it.draft.code.equals(code, ignoreCase = true) }
        if (recommendations.size != 1) {
            return if (recommendations.isEmpty()) "Активная рекомендация для ${code.uppercase()} не найдена."
            else "Для ${code.uppercase()} найдено несколько рекомендаций. Операция остановлена."
        }
        val recommendation = recommendations.single()
        if (recommendation.draft.trade?.accountId != account.id) {
            return "Рекомендация ${code.uppercase()} привязана к другому счёту. Операция остановлена."
        }
        val existing = orders.find(today.minusDays(365), today).mapTo(hashSetOf()) { it.idempotencyKey }
        return when (val plan = ShadowOrderPlanner.plan(recommendation, account, existing)) {
            is ShadowOrderPlan.Rejected -> "Sandbox-заявка отклонена: ${plan.reason}."
            is ShadowOrderPlan.Accepted -> {
                val receipt = executor.submit(account, plan.intent)
                "Sandbox-заявка отправлена. ${code.uppercase()}, лотов: ${receipt.requestedLots}, статус: ${receipt.status}."
            }
        }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(ShadowOrderService::class.java)
        val MOSCOW = java.time.ZoneId.of("Europe/Moscow")
        const val USAGE = "Использование: /shadow [status|import|reconcile|submit ТИКЕР]"
    }
}
