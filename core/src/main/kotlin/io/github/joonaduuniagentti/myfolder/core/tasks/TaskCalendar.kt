package io.github.joonaduuniagentti.myfolder.core.tasks

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields

/**
 * Something in the calendar. For now only tasks are there. An event of a calendar outside
 * MyFolder can become another kind of item, with an [end] of its own.
 */
class CalendarItem(
    val taskId: String,
    val title: String,
    /** As 0xRRGGBB. */
    val color: Int,
    /** Where it is from, for example "Lista: Koti". */
    val source: String,
    val start: LocalDateTime,
    val end: LocalDateTime,
    val allDay: Boolean,
)

/** One day of the calendar. */
class CalendarDay(val date: LocalDate, val allDay: List<CalendarItem>, val timed: List<CalendarItem>) {
    val isEmpty: Boolean get() = allDay.isEmpty() && timed.isEmpty()
}

/** Where an item is drawn in the column of its day: minutes from midnight, and its place beside those at the same time. */
class CalendarBlock(val item: CalendarItem, val top: Int, val bottom: Int) {
    var column = 0
        internal set
    var columns = 1
        internal set
}

object TaskCalendar {
    const val AGENDA_DAYS = 14

    val months = listOf(
        "tammikuu", "helmikuu", "maaliskuu", "huhtikuu", "toukokuu", "kesäkuu", "heinäkuu", "elokuu", "syyskuu", "lokakuu", "marraskuu", "joulukuu",
    )

    fun monday(day: LocalDate): LocalDate = day.minusDays((day.dayOfWeek.value - 1).toLong())

    fun week(day: LocalDate): Int = day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)

    /** The unfinished tasks that have a day, of all the views. */
    fun items(board: Board): List<CalendarItem> = board.lists.flatMap { list ->
        list.tasks.filter { !it.done && it.due != null }.map { task ->
            val start = if (task.time == null) task.due!!.atStartOfDay() else task.due!!.atTime(task.time)
            CalendarItem(
                task.id, task.text, list.color, "Lista: ${list.name.ifBlank { "Nimetön" }}", start,
                if (task.time == null) start.plusDays(1) else start.plusMinutes(30), task.time == null,
            )
        }
    }

    fun days(items: List<CalendarItem>, from: LocalDate, count: Int): List<CalendarDay> = (0 until count).map { n ->
        val day = from.plusDays(n.toLong())
        val on = items.filter { it.start < day.plusDays(1).atStartOfDay() && it.end > day.atStartOfDay() }
        CalendarDay(day, on.filter { it.allDay }.sortedBy { it.title.lowercase() }, on.filter { !it.allDay }.sortedBy { it.start })
    }

    /** The tasks whose day has passed. */
    fun overdue(items: List<CalendarItem>, today: LocalDate): List<CalendarItem> =
        items.filter { it.start.toLocalDate() < today && it.end <= today.atStartOfDay() }.sortedBy { it.start }

    /** Places the items of a day so that those at the same time are side by side. */
    fun blocks(day: CalendarDay): List<CalendarBlock> {
        val start = day.date.atStartOfDay()
        val blocks = day.timed.map { item ->
            val top = if (item.start <= start) 0 else minOf(DAY - SHORTEST, item.start.hour * 60 + item.start.minute)
            val bottom = if (item.end >= start.plusDays(1)) DAY else ChronoUnit.MINUTES.between(start, item.end).toInt()
            CalendarBlock(item, top, maxOf(bottom, top + SHORTEST))
        }
        var together = ArrayList<CalendarBlock>()
        fun place() {
            val ends = ArrayList<Int>()
            for (block in together) {
                val free = ends.indexOfFirst { it <= block.top }
                block.column = if (free >= 0) free else ends.size
                if (free >= 0) ends[free] = block.bottom else ends += block.bottom
            }
            for (block in together) block.columns = ends.size
            together = ArrayList()
        }
        for (block in blocks) {
            if (together.isNotEmpty() && block.top >= together.maxOf { it.bottom }) place()
            together += block
        }
        place()
        return blocks
    }

    private const val DAY = 24 * 60
    private const val SHORTEST = 30
}
