package ru.enzolu.invest.domain.time

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Moscow Exchange time zone; all trading dates are Moscow dates. */
val MOSCOW: ZoneId = ZoneId.of("Europe/Moscow")

fun Instant.moscowDate(): LocalDate = atZone(MOSCOW).toLocalDate()
