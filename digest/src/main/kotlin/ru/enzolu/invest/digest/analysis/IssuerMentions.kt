package ru.enzolu.invest.digest.analysis

/** Candidate mentions only. Names and EMITTER_ID checked against ISS descriptions, 2026-12-16. */
internal class IssuerMentions(ids: Map<String, String?>) {
    private val tickers = ids.entries.groupBy({ it.value }, { it.key })

    fun inTitle(title: String): List<String> = names.flatMap { (id, pattern) ->
        if (id in tickers && pattern.containsMatchIn(title)) tickers[id].orEmpty() else emptyList()
    }.sorted()

    private companion object {
        val names = mapOf(
            "484" to "Сбербанк", "269" to "Банк ВТБ", "711" to "Газпром", "770" to "ЛУКОЙЛ",
            "651" to "Роснефть", "1074" to "НОВАТЭК", "1399" to "Норникель|Нор[.]Никель",
            "886" to "Магнит", "852" to "Татнефть", "1406" to "Сургутнефтегаз",
        ).mapValues { (_, name) -> Regex("""(?iuU)(?<![\w-])(?:$name)(?![\w-])""") }
    }
}
