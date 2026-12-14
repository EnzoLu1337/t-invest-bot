package ru.enzolu.invest.telegram

import ru.enzolu.invest.digest.corporate.CalendarPage

class CorporateCommand(private val runPage: (CalendarPage) -> String) {
    fun run(command: String, args: String): String {
        if (args.isNotBlank()) return "Команда $command не принимает аргументы."
        return runPage(CalendarPage.valueOf(command.removePrefix("/").uppercase()))
    }
}
