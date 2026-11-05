package ru.enzolu.invest.marketdata.moex

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test

class IssTableTest {

    private val body = """
        {"history": {"columns": ["TRADEDATE", "LEGALCLOSEPRICE", "VALUE", "DURATION", "SECID"],
          "data": [["2026-10-30", 56.6600, 390900837.49, 2188, "SU26233RMFS5"], ["0000-00-00", null, 0, null, null]]},
         "history.cursor": {"columns": ["INDEX", "TOTAL", "PAGESIZE"], "data": [[0, 2, 100]]}}
    """.trimIndent()

    @Test
    fun `reads cells by column name with exact canonical decimals`() {
        val history = IssTable.parse(body).getValue("history")
        val row = history.rows[0]

        history.date(row, "TRADEDATE") shouldBe LocalDate.parse("2026-10-30")
        history.decimal(row, "LEGALCLOSEPRICE") shouldBe BigDecimal("56.66")
        history.decimal(row, "VALUE") shouldBe BigDecimal("390900837.49")
        history.int(row, "DURATION") shouldBe 2188
        history.string(row, "SECID") shouldBe "SU26233RMFS5"
    }

    @Test
    fun `nulls and the zero date read as null`() {
        val history = IssTable.parse(body).getValue("history")
        val row = history.rows[1]

        history.date(row, "TRADEDATE") shouldBe null
        history.decimal(row, "LEGALCLOSEPRICE") shouldBe null
        history.decimal(row, "VALUE") shouldBe BigDecimal.ZERO
        history.int(row, "DURATION") shouldBe null
        history.string(row, "SECID") shouldBe null
    }

    @Test
    fun `cursor block is a table too`() {
        val cursor = IssTable.parse(body).getValue("history.cursor")
        cursor.int(cursor.rows.single(), "TOTAL") shouldBe 2
    }

    @Test
    fun `unknown column is an error`() {
        val history = IssTable.parse(body).getValue("history")
        shouldThrow<IllegalArgumentException> { history.string(history.rows[0], "CLOSE") }.message shouldBe
            "ISS block has no column CLOSE"
    }
}
