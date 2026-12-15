package ru.enzolu.invest.digest.render

/** Escapes text for Telegram HTML parse mode: outside tags only `<`, `>` and `&` must be escaped. */
fun escapeHtml(text: String): String = buildString(text.length) {
    text.forEach { c ->
        when (c) {
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '&' -> append("&amp;")
            else -> append(c)
        }
    }
}

internal fun safeText(value: String): String {
    val limit = 160
    var end = minOf(value.length, limit)
    if (end < value.length && value[end - 1].isHighSurrogate()) end--
    val bounded = buildString {
        for (i in 0 until end) {
            val c = value[i]
            when {
                c.isWhitespace() || c.isISOControl() || c.category == CharCategory.FORMAT -> append(' ')
                c.isHighSurrogate() && (i + 1 == end || !value[i + 1].isLowSurrogate()) -> append('�')
                c.isLowSurrogate() && (i == 0 || !value[i - 1].isHighSurrogate()) -> append('�')
                else -> append(c)
            }
        }
        if (end < value.length) append('…')
    }.trim()
    return escapeHtml(bounded)
}
