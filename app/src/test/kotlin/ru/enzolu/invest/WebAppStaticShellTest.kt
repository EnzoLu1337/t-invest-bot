package ru.enzolu.invest

import java.nio.charset.StandardCharsets
import org.junit.jupiter.api.Test
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.io.path.Path
import kotlin.io.path.readText

class WebAppStaticShellTest {
    @Test
    fun `mini app shell loads telegram init data and calls the sanitized portfolio endpoint`() {
        val html = Path("src/main/resources/static/web/index.html").readText(StandardCharsets.UTF_8)
        val script = Path("src/main/resources/static/web/app.js").readText(StandardCharsets.UTF_8)

        html shouldContain "telegram-web-app.js"
        html shouldContain "/web/app.js"
        html shouldContain "aria-label=\"Разделы\""
        html shouldContain "class=\"app-shell\""
        html shouldContain "id=\"system-status\""
        html shouldContain "role=\"tablist\""
        html shouldContain "data-tab=\"portfolio\""
        html shouldContain "data-tab=\"market\""
        html shouldContain "class=\"tab-panel\""
        html shouldContain "id=\"bottom-nav\""
        html shouldContain "href=\"#portfolio\""
        html shouldContain "href=\"#income\""
        html shouldContain "href=\"#evaluation\""
        html shouldContain "href=\"#research\""
        html shouldContain "href=\"#shadow\""
        html shouldContain "href=\"#status\""
        html shouldContain "Sandbox"
        html shouldContain "id=\"refresh\""
        script shouldContain "telegram.initData"
        script shouldContain "/api/web/portfolio"
        script shouldContain "/api/web/market"
        script shouldContain "/api/web/income"
        script shouldContain "/api/web/evaluation"
        script shouldContain "/api/web/research"
        script shouldContain "/api/web/shadow"
        script shouldContain "/api/web/status"
        script shouldContain "Состояние системы"
        script shouldContain "/api/web/shadow/import"
        script shouldContain "/api/web/shadow/reconcile"
        script shouldContain "Доходы"
        script shouldContain "Качество рекомендаций"
        script shouldContain "Детализация пока пуста"
        script shouldContain "Подтверждающие факты"
        script shouldContain "Условия входа"
        script shouldContain "Условия отмены"
        script shouldContain "Результат Sandbox"
        script shouldContain "currentStatus"
        script shouldContain "Новости MOEX"
        script shouldContain "item.url"
        script shouldContain "income-securities"
        script shouldContain "account.warning"
        script shouldContain "income-range-bar"
        script shouldContain "Загрузка доходов за выбранный период"
        script shouldContain "X-Telegram-Init-Data"
        script shouldContain "textContent"
        script shouldContain "Снимок устарел"
        script shouldContain "Данные неполные"
        script shouldContain "refresh.addEventListener"
        script shouldContain "shadowImport.addEventListener"
        script shouldContain "shadowReconcile.addEventListener"
        script shouldContain "minimumFractionDigits: 2"
        script shouldContain "Портфель Sandbox"
        script shouldContain "Средняя доля исполнения"
        script shouldContain "История заявок"
        script shouldContain "Realized P&L"
        script shouldContain "Unrealized P&L"
        script shouldContain "Портфель Sandbox устарел"
        script shouldContain "Рекомендация #"
        script shouldContain "formatPercent"
        script shouldContain "Фильтры портфеля"
        script shouldContain "account-filter"
        script shouldContain "instrument-filter"
        script shouldContain "class-filter"
        script shouldContain "status-filter"
        script shouldContain "Подробнее об инструменте"
        script shouldContain "График стоимости"
        script shouldContain "График P&L"
        script shouldContain "График исполнения"
        script shouldContain "История рекомендации"
        script shouldContain "Аналитика Sandbox"
        script shouldContain "Источники и свежесть"
        script shouldContain "portfolio"
        script shouldContain "activateTab"
        script shouldContain "Promise.allSettled"
        html shouldContain ">Обновить<"
        script.contains("innerHTML") shouldBe false
        script.contains("TINVEST_TOKEN") shouldBe false
    }
}
