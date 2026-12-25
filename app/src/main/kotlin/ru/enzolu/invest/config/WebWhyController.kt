package ru.enzolu.invest.config

import java.time.LocalDate
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.port.DigestObservation
import ru.enzolu.invest.domain.port.ObservationHistory
import ru.enzolu.invest.domain.port.LastIssue
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebWhyController(private val auth: TelegramWebAppAuth, private val source: WebWhySource) {
    @GetMapping("/why/available")
    fun available(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @RequestParam(required = false) date: String?,
    ): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        val day = if (date == null) source.latestDay() ?: return ResponseEntity.ok(emptyList<WebWhyOption>())
            else parseDay(date) ?: return ResponseEntity.badRequest().build()
        return ResponseEntity.ok((1..6).mapNotNull { number ->
            source.find(number, day)?.takeIf { it.date == day.toString() && it.number == number }?.option()
        })
    }

    private fun parseDay(date: String) = date.takeIf { it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) }
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    @GetMapping("/why")
    fun why(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @RequestParam number: String,
        @RequestParam(required = false) date: String?,
    ): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        val index = number.toIntOrNull()?.takeIf { it in 1..6 } ?: return ResponseEntity.badRequest().build()
        val day = date?.let { parseDay(it) ?: return ResponseEntity.badRequest().build() }
        return source.find(index, day)?.let { ResponseEntity.ok(it) }
            ?: ResponseEntity.ok(WebUnavailableResponse("UNAVAILABLE", "Разбор не найден в сохранённой официальной сводке"))
    }
}

fun interface WebWhySource {
    fun find(number: Int, date: LocalDate?): WebWhyResponse?
    fun latestDay(): LocalDate? = null
}

data class WebWhyOption(val number: Int, val date: String, val kind: String, val code: String)

private fun WebWhyResponse.option() = WebWhyOption(
    number, date, if (number <= 3) "WATCH" else "RECOMMENDATION", code,
)

data class WebWhyResponse(
    val state: String,
    val number: Int,
    val date: String,
    val code: String,
    val instrumentRef: String,
    val action: String,
    val thesis: String,
    val valuation: String?,
    val reason: String,
    val supportingFacts: List<WebWhyFact>,
    val counterArgument: String,
    val uncertainty: String,
    val validUntil: String?,
    val policyBlocks: List<String>,
    val requestedLots: Long?,
    val maxBudgetRub: String?,
    val reviewKind: String?,
    val reviewReason: String?,
)

data class WebWhyFact(
    val id: String,
    val metric: String,
    val value: String,
    val unit: String,
    val date: String,
    val source: String,
)

private fun DigestObservation.toWebWhy(number: Int): WebWhyResponse {
    val draft = recommendation
    val reason = entry.reason
    val counter = entry.counterArgument
    val uncertainty = entry.uncertainty
    val factIds = (reason.evidence + counter.evidence + uncertainty.evidence).toSet()
    val facts = facts.filter { it.id in factIds }.map(Fact::toWebWhy)
    return WebWhyResponse(
        state = "FRESH",
        number = number,
        date = date.toString(),
        code = draft?.code ?: code,
        instrumentRef = entry.instrumentRef,
        action = draft?.action?.name ?: "WATCH",
        thesis = draft?.thesis?.businessView ?: reason.text,
        valuation = draft?.thesis?.valuationView,
        reason = draft?.reason ?: reason.text,
        supportingFacts = facts,
        counterArgument = draft?.counterArgument ?: counter.text,
        uncertainty = draft?.uncertainty ?: uncertainty.text,
        validUntil = draft?.validUntil?.toString(),
        policyBlocks = draft?.blocks?.sorted().orEmpty(),
        requestedLots = draft?.trade?.requestedLots?.toLong(),
        maxBudgetRub = draft?.trade?.maxBudgetRub?.toPlainString(),
        reviewKind = reviewKind?.name,
        reviewReason = reviewReason?.text,
    )
}

private fun Fact.toWebWhy() = WebWhyFact(
    id = id,
    metric = metric.name,
    value = value.displayText(),
    unit = when (val current = value) {
        is FactValue.Decimal -> current.unit.name
        is FactValue.Day -> "DATE"
    },
    date = date.toString(),
    source = source.name,
)

private fun FactValue.displayText(): String = when (this) {
    is FactValue.Decimal -> amount.toPlainString() + (currency?.let { " $it" }.orEmpty())
    is FactValue.Day -> date.toString()
}

fun observationWebWhySource(observations: ObservationHistory, issue: LastIssue): WebWhySource = object : WebWhySource {
    override fun latestDay() = issue.firstPart()?.day
    override fun find(number: Int, date: LocalDate?) = observations.find(number, date)?.toWebWhy(number)
}
