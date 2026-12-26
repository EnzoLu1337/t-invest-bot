package ru.enzolu.invest.storage.json

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.digest.BondQuoteBasis
import ru.enzolu.invest.domain.instrument.InstrumentUid
import kotlinx.serialization.json.*
import ru.enzolu.invest.domain.digest.TradeTerms

internal object TradeTermsJson {
    fun encode(value: TradeTerms) = with(value) {
        buildJsonObject {
            put("ordinal", ordinal)
            put("accountId", accountId)
            put("accountRef", accountRef)
            put("requestedLots", requestedLots)
            put("lots", lots)
            put("lotSize", lotSize)
            put("maxBudgetRub", maxBudgetRub.toPlainString())
            put("amountRub", amountRub.toPlainString())
            put("cashAfterRub", cashAfterRub.toPlainString())
            put("referenceRub", referenceRub.toPlainString())
            put("referenceAt", referenceAt.toString())
            put("benchmark", benchmark)
            put("benchmarkValue", benchmarkValue.toPlainString())
            put("confidence", confidence.name)
            put("draft", draft)
            put("bond", bond)
            bondQuote?.let { quote ->
                putJsonObject("bondQuote") {
                    put("uid", quote.uid.value)
                    put("code", quote.code)
                    put("board", quote.board)
                    put("date", quote.date.toString())
                    put("cleanPoints", quote.cleanPoints.toPlainString())
                    put("nominalRub", quote.nominalRub.toPlainString())
                    put("accruedRub", quote.accruedRub.toPlainString())
                    quote.tickPoints?.let { put("tickPoints", it.toPlainString()) }
                    quote.nominalValidThrough?.let { put("nominalValidThrough", it.toString()) }
                }
            }
            onEvent?.let { put("onEvent", it.name) }
            invalidateOn?.let { put("invalidateOn", it.name) }
            levels?.let { prices ->
                putJsonObject("levels") {
                    prices.min?.let { put("min", it.toPlainString()) }
                    prices.max?.let { put("max", it.toPlainString()) }
                    prices.below?.let { put("below", it.toPlainString()) }
                    prices.above?.let { put("above", it.toPlainString()) }
                }
            }
        }.toString()
    }

    fun decode(value: String): TradeTerms {
        val fields = Json.parseToJsonElement(value).jsonObject
        fun get(key: String) = fields.getValue(key).jsonPrimitive
        fun amount(key: String) = get(key).content.toBigDecimal()
        return TradeTerms(get("ordinal").int, get("accountId").long, get("accountRef").content,
            get("requestedLots").int, get("lots").int, get("lotSize").int, amount("maxBudgetRub"),
            amount("amountRub"), amount("cashAfterRub"), amount("referenceRub"), Instant.parse(get("referenceAt").content),
            get("benchmark").content, amount("benchmarkValue"), enumValueOf(get("confidence").content),
            get("draft").boolean, get("bond").boolean, fields["levels"]?.jsonObject?.let { levels ->
                fun price(key: String) = levels[key]?.jsonPrimitive?.content?.toBigDecimal()
                ru.enzolu.invest.domain.digest.PriceLevels(price("min"), price("max"), price("below"), price("above"))
            }, fields["onEvent"]?.jsonPrimitive?.content?.let(ru.enzolu.invest.domain.digest.DividendSignal::valueOf),
            fields["invalidateOn"]?.jsonPrimitive?.content?.let(ru.enzolu.invest.domain.digest.DividendSignal::valueOf),
            fields["bondQuote"]?.let { raw ->
                // Corrupt local proof must not invalidate a historical receipt or authorize a new order.
                runCatching {
                    val quote = raw.jsonObject
                    fun field(key: String) = quote.getValue(key).jsonPrimitive.content
                    BondQuoteBasis(InstrumentUid(field("uid")), field("code"), field("board"), LocalDate.parse(field("date")),
                        field("cleanPoints").toBigDecimal(), field("nominalRub").toBigDecimal(),
                        field("accruedRub").toBigDecimal(), quote["tickPoints"]?.jsonPrimitive?.content?.toBigDecimal(),
                        quote["nominalValidThrough"]?.jsonPrimitive?.content?.let(LocalDate::parse))
                }.getOrNull()
            })
    }
}
