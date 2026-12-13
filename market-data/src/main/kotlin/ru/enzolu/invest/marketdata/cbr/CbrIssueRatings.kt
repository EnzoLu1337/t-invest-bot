package ru.enzolu.invest.marketdata.cbr

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import kotlinx.serialization.json.*
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.port.IssueRatingSource
import ru.enzolu.invest.domain.port.MarketDataException

/** The isolated browser submits the public CBR form. Reject partial or ambiguous search results. */
class CbrIssueRatings(builder: RestClient.Builder, baseUrl: String) : IssueRatingSource {
    private val client = builder.baseUrl(baseUrl).build()

    private fun get(path: String, id: String): JsonObject {
        val bytes = client.get().uri(path, id).exchange { _, response ->
            require(response.statusCode.value() == 200 && response.headers.contentType?.isCompatibleWith(MediaType.APPLICATION_JSON) == true)
            response.body.readNBytes(MAX_BYTES + 1).also { require(it.size <= MAX_BYTES) }
        }
        return Json.parseToJsonElement(requireNotNull(bytes).decodeToString(throwOnInvalidSequence = true)).jsonObject
    }

    override fun confirm(isin: String, row: IssueRating): Boolean {
        if (!validIsin(isin) || !row.supportedAssignment) return false
        return try {
            val proof = get("/nkr/{slug}", requireNotNull(row.nkrSlug))
            proof.text("isin") == isin && proof.text("grade") == row.grade && proof.text("published") == row.published.toString()
        } catch (_: Exception) {
            throw MarketDataException("Agency lookup failed")
        }
    }

    override fun search(isin: String, today: LocalDate): List<IssueRating> = try {
        require(validIsin(isin))
        val root = get("/issues/{isin}", isin)
        require(root.text("status") == "success" && root.getValue("errors").jsonArray.isEmpty())
        val data = root.getValue("data").jsonObject
        val rows = data.getValue("itemList").jsonArray
        require("captchaResult" !in data && rows.size <= 25 && data.getValue("itemCount") == JsonPrimitive(rows.size))
        require(data.getValue("pageNumber") == JsonPrimitive(1))
        require(data.getValue("pageCount") == JsonPrimitive(1) || (rows.isEmpty() && data.getValue("pageCount") == JsonPrimitive(0)))
        rows.map { parse(it.jsonObject, isin, today) }.also { ratings ->
            require(ratings.distinctBy { it.agency }.size == ratings.size)
        }
    } catch (_: Exception) {
        throw MarketDataException("Rating lookup failed")
    }

    private fun parse(row: JsonObject, isin: String, today: LocalDate): IssueRating {
        require(row.text("isin") == isin)
        val type = row.text("objectType").substringBefore(' ')
        require(type in setOf("TBND", "TMNB"))
        val agency = row.text("kraName").trim()
        require(agency.isNotEmpty() && agency.length <= 96 && agency.none { it.isISOControl() || it in "<>" })
        val date = LocalDate.parse(row.text("releaseDate"), DATE)
        require(date <= today)
        val actions = row.text("ratingAction").split(',').map { it.trim().substringBefore(' ') }
        require(actions.all { it in ACTIONS })
        val grade = if ("WD" in actions) null else row.text("ratingValue").trim().also { require(GRADE.matches(it)) }
        val observation = IssueRating(agency, grade, date, type, actions.joinToString(","))
        val url = (row["releaseUrl"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return observation.copy(releaseUrl = url).takeIf { it.supportedAssignment } ?: observation
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.also { require(it.isString) }.content

    private companion object {
        const val MAX_BYTES = 65_536
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)
        val GRADE = Regex("[A-Za-z][A-Za-z0-9.+()|_-]{0,31}")
        val ACTIONS = setOf("NW", "AF", "DG", "UP", "WD", "OT", "WDP", "AFP", "ORP", "WR", "EWR", "RWR")
    }
}
