package ru.enzolu.invest.storage.json

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.CorporateEvidence
import ru.enzolu.invest.domain.digest.DigestAccount
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.portfolio.BrokerAccountType

class DigestArchiveJsonTest {
    private val date = LocalDate.parse("2026-12-08")
    private val now = Instant.parse("2026-12-08T16:15:00Z")
    private val account = DigestAccount("A1", BrokerAccountType.BROKERAGE, date, now, emptyList(), emptyList(), emptySet())
    private val sheet = FactSheet(date, now, listOf(account), emptyList(), emptyList(), emptySet(), emptyList(), null, false)
    private val archive = DigestArchive(sheet, null, Commentary.Absent(NoCommentary.DISABLED))

    @Test
    fun `archive versions differ only by presence of the local section`() {
        val legacy = Json.parseToJsonElement(DigestArchiveJson.encode(archive)).jsonObject
        val enabled = Json.parseToJsonElement(DigestArchiveJson.encode(archive.copy(facts = sheet.copy(corporate = emptyList())))).jsonObject

        legacy.getValue("schemaVersion").jsonPrimitive.content shouldBe "1"
        legacy.getValue("factSheet").jsonObject.containsKey("corporate") shouldBe false
        enabled.getValue("schemaVersion").jsonPrimitive.content shouldBe "2"
        enabled.getValue("factSheet").jsonObject.getValue("corporate").jsonArray.isEmpty() shouldBe true
        enabled.getValue("factSheet").jsonObject - "corporate" shouldBe legacy.getValue("factSheet").jsonObject
    }

    @Test
    fun `archive encodes check provenance and exact string-valued calculation inputs`() {
        val local = CorporateEvidence("A1", "H1", "TEST", "PAYMENT", date.plusDays(2), 61L, now,
            mapOf("perShare" to "10.000000001", "quantity" to "1", "estimatedAmount" to "10.000000001"), "Q * D")
        val encoded = DigestArchiveJson.encode(archive.copy(facts = sheet.copy(corporate = listOf(local))))
        val row = Json.parseToJsonElement(encoded).jsonObject.getValue("factSheet").jsonObject
            .getValue("corporate").jsonArray.single().jsonObject

        row.getValue("accountRef").jsonPrimitive.content shouldBe "A1"
        row.getValue("subject").jsonPrimitive.content shouldBe "H1"
        row.getValue("label").jsonPrimitive.content shouldBe "TEST"
        row.getValue("role").jsonPrimitive.content shouldBe "PAYMENT"
        row.getValue("date").jsonPrimitive.content shouldBe "2026-12-10"
        row.getValue("checkId").jsonPrimitive.content shouldBe "61"
        row.getValue("checkedAt").jsonPrimitive.content shouldBe "2026-12-08T16:15:00Z"
        row.getValue("formula").jsonPrimitive.content shouldBe "Q * D"
        val amount = row.getValue("values").jsonObject.getValue("perShare").jsonPrimitive
        amount.isString shouldBe true
        amount.content shouldBe "10.000000001"
        row.getValue("inputs").jsonArray.isEmpty() shouldBe true
    }
}
