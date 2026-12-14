package ru.enzolu.invest.telegram

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.HexFormat
import ru.enzolu.invest.digest.run.RunReply
import ru.enzolu.invest.domain.digest.DeliveryFailure

class DigestCommand(
    private val destination: String,
    private val run: (String) -> RunReply,
) {
    fun run(messageId: Long, args: String): String? {
        if (args.isNotBlank()) return USAGE
        val key = sha256Hex("digest-command-v1\n$destination\n$messageId")
        return deliver(key)
    }

    fun callback(queryId: String): String? = deliver(sha256Hex("digest-callback-v1\n$destination\n$queryId"))

    private fun deliver(key: String): String? {
        return when (val reply = run(key)) {
            RunReply.Delivered, RunReply.Duplicate, RunReply.Skipped -> null
            RunReply.Busy -> "Сводка уже собирается"
            RunReply.Waiting -> "Сводка подготовлена. Отправка отложена"
            RunReply.ManualCap -> "Лимит ручных сводок на сегодня исчерпан"
            RunReply.InternalFailure -> INTERNAL_ERROR
            is RunReply.DeliveryUnknown -> "Не удалось подтвердить отправку сводки за ${reply.date.ruDate()}. Повторной отправки не будет"
            is RunReply.DeliveryFailed -> buildString {
                append("Сводка за ${reply.date.ruDate()} не доставлена")
                if (reply.reason == DeliveryFailure.DESTINATION_CHANGED) append(". Настройки получателя изменились")
            }
        }
    }

    private fun LocalDate.ruDate(): String = format(DATE_FORMAT)

    private companion object {
        const val USAGE = "Использование: /digest"
        const val INTERNAL_ERROR = "Не удалось выполнить команду: внутренняя ошибка, подробности в логах."
        val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

        fun sha256Hex(value: String): String = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8)),
        )
    }
}
