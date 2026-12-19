package ru.enzolu.invest.digest.render

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters.nextOrSame

data class CalendarMove(val from: LocalDate, val to: LocalDate)

internal class WeeklySlot(private val day: DayOfWeek, moves: List<CalendarMove>) {
    private val changes = moves.associate { it.from to it.to }

    init {
        require(changes.size == moves.size)
        moves.forEach { (from, to) ->
            require(from.dayOfWeek == day && from != to)
            require(to > date(from.minusWeeks(1)) && to < date(from.plusWeeks(1)))
            require(to > from.minusWeeks(1) && to < from.plusWeeks(1))
        }
    }

    private fun date(base: LocalDate) = changes[base] ?: base

    // The previous nominal date may still be ahead, or this week's may have passed early.
    fun next(today: LocalDate): CalendarMove {
        val nominal = today.with(nextOrSame(day))
        val from = listOf(nominal.minusWeeks(1), nominal, nominal.plusWeeks(1)).first { date(it) >= today }
        return CalendarMove(from, date(from))
    }
}
