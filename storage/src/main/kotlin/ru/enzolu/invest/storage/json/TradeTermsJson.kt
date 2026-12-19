package ru.enzolu.invest.storage.json

import java.time.Instant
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
            get("draft").boolean, get("bond").boolean)
    }
}
