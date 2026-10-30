package ru.enzolu.invest.telegram.api

/** Replaces every occurrence of [secret] in [text]; used for exception messages that may contain request URLs. */
internal fun maskSecret(text: String, secret: String): String =
    if (secret.isBlank()) text else text.replace(secret, "***")
