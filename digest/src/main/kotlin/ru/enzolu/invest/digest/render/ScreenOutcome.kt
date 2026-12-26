package ru.enzolu.invest.digest.render

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.digest.analysis.MissingShareData
import ru.enzolu.invest.domain.time.MOSCOW

/** Local review context. A successful screen does not imply a purchase decision. */
enum class WeeklyScreenStatus(val label: String) {
    NO_SCREEN("За эту неделю нет сохранённого отбора. Проверьте /ideas."),
    STALE("Есть только прошлый отбор. Проверьте условия нового отбора в /ideas."),
    FAILED("Не удалось завершить отбор. Срок повтора смотрите в /ideas."),
    EMPTY("Недельный отбор завершён без подходящих кандидатов."),
    ELIGIBLE("В недельном отборе есть кандидаты для разбора."),
    FILTERED("После проверки ограничений в недельной подборке не осталось кандидатов."),
    NO_NEED("По текущей политике и распределению новый отбор не требуется."),
    INPUT_INCOMPLETE("Для отбора не хватает данных. Проверьте /ideas."),
    MARKET_CLOSED("Отбор доступен в торговый день. Дату смотрите в /ideas."),
    RUNNING("Недельный отбор ещё идёт. Результат появится в /ideas."),
    BUDGET_USED("Недельный лимит исчерпан. Новый отбор возможен со следующей недели."),
    PARTIAL("Недельный отбор выполнен частично. Подробности в /ideas.");

    val digestLabel: String get() = when (this) {
        NO_SCREEN -> "Недельный отбор новых бумаг ещё не выполнен."
        STALE -> "Свежего отбора новых бумаг за эту неделю нет."
        FAILED -> "Отбор новых бумаг завершился с ошибкой."
        INPUT_INCOMPLETE -> "Для отбора новых бумаг недостаточно данных."
        MARKET_CLOSED -> "Отбор новых бумаг отложен до торгового дня."
        RUNNING -> "Отбор новых бумаг ещё идёт."
        PARTIAL -> "Недельный отбор новых бумаг выполнен частично."
        else -> label
    }
}

enum class ScreenState(val label: String) {
    IDLE("Нет данных об отборе после запуска бота"),
    RUNNING("Отбор выполняется"),
    INPUT_INCOMPLETE("Проверьте снимок портфеля, политику и исключения"),
    MARKET_CLOSED("Нет основной торговой сессии"),
    NO_NEED("Текущая политика и распределение не требуют отбора"),
    BUDGET_USED("Недельный лимит исчерпан"),
    ALREADY_SAVED("Отбор за неделю уже сохранён"),
    EMPTY("Отбор завершён без подходящих кандидатов"),
    PARTIAL("Отбор выполнен частично"),
    SOURCE_FAILED("Не удалось завершить отбор"),
    SAVED("Отбор сохранён"),
}

/** A null count means that no category was saved. Zero is a completed empty screen. */
internal fun ScreenState.weeklyStatus(saved: Int?, previous: Boolean, eligible: Boolean): WeeklyScreenStatus = when {
    this == ScreenState.RUNNING -> WeeklyScreenStatus.RUNNING
    this == ScreenState.PARTIAL -> WeeklyScreenStatus.PARTIAL
    this == ScreenState.SOURCE_FAILED -> if (saved == null) WeeklyScreenStatus.FAILED else WeeklyScreenStatus.PARTIAL
    this == ScreenState.INPUT_INCOMPLETE -> WeeklyScreenStatus.INPUT_INCOMPLETE
    eligible -> WeeklyScreenStatus.ELIGIBLE
    this == ScreenState.NO_NEED -> WeeklyScreenStatus.NO_NEED
    this == ScreenState.BUDGET_USED -> WeeklyScreenStatus.BUDGET_USED
    this == ScreenState.MARKET_CLOSED -> WeeklyScreenStatus.MARKET_CLOSED
    saved == 0 -> WeeklyScreenStatus.EMPTY
    saved != null -> WeeklyScreenStatus.FILTERED
    previous -> WeeklyScreenStatus.STALE
    else -> WeeklyScreenStatus.NO_SCREEN
}

enum class ScreenCategory(val label: String) {
    INPUT("подготовка"), SHARES("акции"), BONDS("облигации"), FUNDS("фонды"), STORAGE("сохранение"), WORKER("запуск"),
    SHARE_DATA("акции, не хватает сведений о бумагах или оборотах за 20 сессий"),
}

data class ScreenOutcome(
    val week: LocalDate,
    val state: ScreenState = ScreenState.IDLE,
    val attemptedAt: Instant? = null,
    val completedAt: Instant? = null,
    val category: ScreenCategory? = null,
    val selected: Int = 0,
    val completedCategories: Int = 0,
    val failedCategories: Int = 0,
    val nextEligibleAt: Instant? = null,
) {
    val detail: String get() = buildString {
        append(state.label)
        category?.let { append(" · ").append(it.label) }
        append(" · неделя с ").append(RuFormat.date(week))
        if (completedCategories > 0) append(" · кандидатов $selected")
        if (failedCategories > 0) append(" · ошибок $failedCategories")
        nextEligibleAt?.let {
            if (state == ScreenState.MARKET_CLOSED)
                append(" · следующий торговый день ").append(RuFormat.date(it.atZone(MOSCOW).toLocalDate()))
            else append(" · повтор с ").append(stamp.format(it)).append(" МСК")
        }
    }

    private companion object {
        val stamp = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
    }
}

/** Successful empty screens release slots. Failed sources retain their reservation for a later attempt. */
internal class WeeklySelection(private val running: ScreenOutcome, var remaining: Int) {
    private var selected = 0
    private var completed = 0
    private var failed = 0
    private var firstFailure: ScreenCategory? = null
    private var stage = ScreenCategory.INPUT

    fun <T> attempt(category: ScreenCategory, slots: Int, select: () -> T, save: (T) -> Int?) {
        stage = category
        try {
            val result = select()
            stage = ScreenCategory.STORAGE
            val count = save(result)
            if (count == null) {
                // A concurrent insert won. Its slot count is unknown until the next read.
                remaining = 0
                return
            }
            selected += count
            remaining -= count
            completed++
        } catch (e: InterruptedException) {
            throw e
        } catch (error: Exception) {
            remaining -= slots
            failed++
            if (firstFailure == null) firstFailure = if (error is MissingShareData) ScreenCategory.SHARE_DATA else stage
        }
    }

    fun finish(at: Instant): ScreenOutcome = running.copy(
        state = when {
            failed > 0 && completed > 0 -> ScreenState.PARTIAL
            failed > 0 -> ScreenState.SOURCE_FAILED
            completed == 0 -> ScreenState.ALREADY_SAVED
            selected == 0 -> ScreenState.EMPTY
            else -> ScreenState.SAVED
        },
        completedAt = at, category = firstFailure, selected = selected, completedCategories = completed,
        failedCategories = failed, nextEligibleAt = if (failed == 0) null else at.plusSeconds(3600),
    )
}
