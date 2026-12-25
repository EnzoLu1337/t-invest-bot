package ru.enzolu.invest.marketdata.cbr

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import kotlinx.serialization.json.*
import org.springframework.http.MediaType
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.port.RatingLookupException
import ru.enzolu.invest.domain.port.RatingStage
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.port.IssueRatingSource
import ru.enzolu.invest.domain.port.MarketDataException

/** The isolated browser submits the public CBR form. Reject partial or ambiguous search results. */
class CbrIssueRatings(builder: RestClient.Builder, baseUrl: String) : IssueRatingSource {
    private val client = builder.baseUrl(baseUrl).build()

    private fun get(path: String, id: String): JsonObject {
        return requireNotNull(client.get().uri(path, id).exchange { _, response ->
            val status = response.statusCode.value()
            if (status !in setOf(200, 503)) throw RatingLookupException(RatingStage.SEARCH_FAILED)
            require(response.headers.contentType?.isCompatibleWith(MediaType.APPLICATION_JSON) == true)
            val bytes = response.body.readNBytes(MAX_BYTES + 1)
            require(bytes.size <= MAX_BYTES)
            val body = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
            if (status == 503) {
                val code = (body["error"] as? JsonPrimitive)?.content
                throw RatingLookupException(BROWSER_FAILURES[code] ?: RatingStage.SEARCH_FAILED)
            }
            body
        })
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
        try {
            rows.map { parse(it.jsonObject, isin, today) }.also { ratings ->
                require(ratings.distinctBy { it.agency }.size == ratings.size)
            }
        } catch (_: Exception) {
            throw RatingLookupException(RatingStage.PARSER_REJECTED)
        }
    } catch (e: RatingLookupException) {
        throw e
    } catch (e: ResourceAccessException) {
        val timeout = generateSequence<Throwable>(e) { it.cause }.take(8).any {
            it is java.net.http.HttpTimeoutException || it is java.net.SocketTimeoutException
        }
        throw RatingLookupException(if (timeout) RatingStage.TIMEOUT else RatingStage.CONNECTION)
    } catch (_: Exception) {
        throw RatingLookupException(RatingStage.INVALID_ENVELOPE)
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
        val BROWSER_FAILURES = listOf(
            RatingStage.BUSY, RatingStage.BROWSER_START, RatingStage.NAVIGATION, RatingStage.CHALLENGE,
            RatingStage.TIMEOUT, RatingStage.INVALID_ENVELOPE, RatingStage.REGISTRY_ERROR,
        ).associateBy { it.name }
        const val MAX_BYTES = 65_536
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)
        val GRADE = Regex("[A-Za-z][A-Za-z0-9.+()|_-]{0,31}")
        val ACTIONS = setOf("NW", "AF", "DG", "UP", "WD", "OT", "WDP", "AFP", "ORP", "WR", "EWR", "RWR")
    }
}
