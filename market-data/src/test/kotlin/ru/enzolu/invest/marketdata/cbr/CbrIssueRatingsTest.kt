package ru.enzolu.invest.marketdata.cbr

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.RatingLookupException
import ru.enzolu.invest.domain.port.RatingStage

class CbrIssueRatingsTest {
    private val isin = "RU0000000011"
    private val day = LocalDate.parse("2026-10-30")
    private val row = """{"isin":"$isin","objectType":"TBND – облигационный займ","kraName":"НКР","ratingValue":"A+.ru","releaseDate":"13.07.2026","ratingAction":"NW – первичное присвоение кредитного рейтинга"}"""
    private fun envelope(rows: String, count: Int = 1) =
        """{"status":"success","errors":[],"data":{"pageCount":1,"pageNumber":1,"itemCount":$count,"itemList":[$rows]}}"""

    private fun search(response: String): List<IssueRating> {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        server.expect(requestTo("http://localhost:8787/issues/$isin")).andRespond(withSuccess(response, MediaType.APPLICATION_JSON))
        return CbrIssueRatings(builder, "http://localhost:8787").search(isin, day).also { server.verify() }
    }

    @Test
    fun `agency evidence must independently match issue grade and publication`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val source = CbrIssueRatings(builder, "http://localhost:8787")
        val candidate = IssueRating("НКР", "A+.ru", LocalDate.parse("2026-07-13"), "TBND", "NW",
            "https://ratings.ru/ratings/press-releases/Example-RA-130726/")
        val evidence = """{"isin":"$isin","grade":"A+.ru","published":"2026-07-13"}"""
        val responses = listOf(evidence, evidence.replace(isin, "RU0000000029"), evidence.replace("A+.ru", "A.ru"),
            evidence.replace("07-13", "07-14"))
        responses.forEach { server.expect(requestTo("http://localhost:8787/nkr/Example-RA-130726"))
            .andRespond(withSuccess(it, MediaType.APPLICATION_JSON)) }
        responses.indices.map { source.confirm(isin, candidate) } shouldBe listOf(true, false, false, false)
        source.confirm(isin, candidate.copy(action = "WD")) shouldBe false
        server.verify()
    }

    @Test
    fun `keeps only an exact NKR release pointer and ignores CBR confirmation claims`() {
        fun parse(url: String) = search(envelope(row.dropLast(1) +
            ""","releaseUrl":"$url","confirmedAt":"2026-07-13T00:00:00Z"}""")).single()
        val url = "https://ratings.ru/ratings/press-releases/Example-RA-130726/"
        parse(url) shouldBe search(envelope(row)).single().copy(releaseUrl = url)
        for (bad in listOf(url.replace("ratings.ru", "ratings.ru.example"), url + "?other", url.replace("https:", "http:"))) {
            parse(bad) shouldBe search(envelope(row)).single()
        }
    }

    @Test
    fun `keeps original scale, date and explicit withdrawals without a grade`() {
        val structured = row.replace("TBND", "TMNB").replace("A+.ru", "AAA(ru.sf)").replace("НКР", "АКРА (АО)")
        val withdrawn = row.replace("NW – первичное присвоение кредитного рейтинга", "WD – отзыв кредитного рейтинга").replace("A+.ru", "")
        search(envelope("$structured,$withdrawn", 2)) shouldBe listOf(
            IssueRating("АКРА (АО)", "AAA(ru.sf)", LocalDate.parse("2026-07-13"), "TMNB", "NW"),
            IssueRating("НКР", null, LocalDate.parse("2026-07-13"), "TBND", "WD"),
        )
        search(envelope("", 0)) shouldBe emptyList()
    }

    @Test
    fun `challenge error partial response mismatched ISIN non-bond future publication or unknown action fails closed`() {
        listOf(
            """{"status":"success","data":{"captchaResult":false}}""", envelope(row).replace("success", "error"),
            envelope(row, 2), envelope(row).replace("pageCount\":1", "pageCount\":2"),
            envelope(row.replace(isin, "RU0000000029")), envelope(row.replace("TBND", "BANK")),
            envelope(row.replace("13.07.2026", "31.10.2026")), envelope(row.replace("NW –", "XY –")),
            envelope(row.replace("A+.ru", "")), envelope(row.replace("НКР", "<script>")),
        ).forEach { response ->
            shouldThrow<MarketDataException> { search(response) }.message shouldBe "Rating lookup failed"
        }
    }

    @Test
    fun `only trusted stages cross the browser boundary`() {
        for (code in listOf("BROWSER_START", "TIMEOUT", "NAVIGATION", "CHALLENGE", "REGISTRY_ERROR", "INVALID_ENVELOPE", "BUSY", "CONFIRMED", "private-error")) {
            val builder = RestClient.builder()
            val server = MockRestServiceServer.bindTo(builder).build()
            server.expect(requestTo("http://localhost:8787/issues/$isin")).andRespond(
                org.springframework.test.web.client.response.MockRestResponseCreators
                    .withStatus(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE)
                    .contentType(MediaType.APPLICATION_JSON).body("""{"error":"$code"}"""),
            )
            val error = shouldThrow<RatingLookupException> { CbrIssueRatings(builder, "http://localhost:8787").search(isin, day) }
            error.message shouldBe "Rating lookup failed"
            error.stage.name shouldBe if (code in listOf("private-error", "CONFIRMED")) "SEARCH_FAILED" else code
            server.verify()
        }
    }

    @Test
    fun `transport failure malformed envelope and wrong issue have separate categories`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        server.expect(requestTo("http://localhost:8787/issues/$isin")).andRespond { throw java.net.ConnectException("private") }
        shouldThrow<RatingLookupException> { CbrIssueRatings(builder, "http://localhost:8787").search(isin, day) }
            .stage shouldBe RatingStage.CONNECTION
        shouldThrow<RatingLookupException> { search(envelope(row, 2)) }.stage shouldBe RatingStage.INVALID_ENVELOPE
        shouldThrow<RatingLookupException> { search(envelope(row.replace(isin, "RU0000000029"))) }
            .stage shouldBe RatingStage.PARSER_REJECTED
    }

}
