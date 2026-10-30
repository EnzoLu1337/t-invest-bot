package ru.enzolu.invest.telegram

const val TELEGRAM_MESSAGE_LIMIT = 4096

/**
 * Splits [text] into parts of at most [limit] UTF-16 chars, cutting at the last line break that fits (the break itself
 * is dropped). A single line longer than [limit] is hard-cut, never inside a surrogate pair. Rendered HTML keeps every
 * tag within one line, so line cuts never break markup.
 */
fun splitMessage(text: String, limit: Int = TELEGRAM_MESSAGE_LIMIT): List<String> {
    require(limit >= 2) { "Limit too small: $limit" }
    val parts = mutableListOf<String>()
    var rest = text
    while (rest.length > limit) {
        val lineBreak = rest.lastIndexOf('\n', limit)
        if (lineBreak > 0) {
            parts += rest.substring(0, lineBreak)
            rest = rest.substring(lineBreak + 1)
        } else {
            val cut = if (Character.isHighSurrogate(rest[limit - 1])) limit - 1 else limit
            parts += rest.substring(0, cut)
            rest = rest.substring(cut)
        }
    }
    parts += rest
    return parts
}
