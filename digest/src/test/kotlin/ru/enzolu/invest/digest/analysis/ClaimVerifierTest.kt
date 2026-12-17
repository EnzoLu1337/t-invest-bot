package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.port.FetchedPage

class ClaimVerifierTest {
    private val now = Instant.parse("2026-12-15T21:05:00Z")
    private val day = LocalDate.parse("2026-12-16")
    private fun claim(site: String, raw: String = "83,36", date: LocalDate? = day) =
        ClaimInput("https://$site/rates", "USD «курс» – $raw", "CBR:USD:$date", raw, "RUB", date)
    private fun check(vararg inputs: ClaimInput) = ClaimVerifier.verify(inputs.toList(),
        inputs.map { FetchedPage(it.url, it.quote.replace("«курс» –", "\"курс\"  -"), now) }, now)

    @Test
    fun `publisher groups never double count subdomains and conflicts require comparable evidence`() {
        val a = claim("www.finmarket.ru")
        val b = claim("rbc.ru", "83,3600")
        check(a, a.copy(url = "https://finmarket.ru/copy")).map { it.verification }.distinct() shouldBe listOf(Verification.REPORTED)
        check(a, b).map { it.verification }.distinct() shouldBe listOf(Verification.CONFIRMED)
        val primary = claim("cbr.ru")
        check(primary).single().verification shouldBe Verification.CONFIRMED
        check(primary, claim("finmarket.ru", "83,37")).map { it.verification }.distinct() shouldBe listOf(Verification.CONTESTED)
        check(primary, claim("cbr.ru.fake", "83,37")).map { it.verification } shouldBe
            listOf(Verification.CONFIRMED, Verification.UNVERIFIED)
        check(a, b.copy(unit = "EUR")).first().verification shouldBe Verification.REPORTED
        check(a, b.copy(metricKey = "other")).first().verification shouldBe Verification.REPORTED
    }

    @Test
    fun `numeric keys cannot join different effective dates or instrument identities`() {
        val first = claim("finmarket.ru")
        val second = claim("rbc.ru").copy(eventDate = day.minusDays(1))
        check(first, second).first().verification shouldBe Verification.REPORTED
        val other = claim("rbc.ru").copy(instrumentUid = ru.enzolu.invest.domain.instrument.InstrumentUid("other"))
        check(first, other).first().verification shouldBe Verification.REPORTED
    }

    @Test
    fun `independent identical nonnumeric reports confirm one fact without merging unrelated events`() {
        val fact = claim("interfax.ru").copy(valueText = null, unit = null, quote = "Торги начались",
            statement = "Торги начались", metricKey = "SBER:start:2026-12-16")
        val second = fact.copy(url = "https://rbc.ru/story")
        check(fact, second).first().verification shouldBe Verification.CONFIRMED
        check(fact, second.copy(statement = "Торги завершены", quote = "Торги завершены")).first().verification shouldBe Verification.REPORTED
        check(fact, second.copy(eventDate = day.minusDays(1))).first().verification shouldBe Verification.REPORTED
    }

    @Test
    fun `missing page invalid value and quote mismatch fail closed`() {
        val a = claim("cbr.ru")
        val pages = listOf(FetchedPage(a.url, a.quote, now))
        val bad = listOf(a.copy(url = "https://moex.com"), a.copy(quote = "wrong"), a.copy(valueText = "83"),
            a.copy(valueText = "курс"), a.copy(unit = null), a.copy(quote = "x".repeat(301)))
        ClaimVerifier.verify(bad, pages, now).map { it.verification }.distinct() shouldBe listOf(Verification.UNVERIFIED)
    }

    @Test
    fun `effective date wins over republication and window uses Moscow dates`() {
        val recent = claim("moex.com").copy(publishedAt = now)
        check(recent.copy(eventDate = day.minusDays(3)), recent.copy(eventDate = day.minusDays(2)),
            recent.copy(eventDate = day.plusDays(1)), recent.copy(eventDate = null), claim("moex.com", date = null))
            .map { it.freshness } shouldBe listOf(ClaimAge.BACKGROUND, ClaimAge.RECENT, ClaimAge.UPCOMING, ClaimAge.RECENT, ClaimAge.UNDATED)
    }
}
