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
