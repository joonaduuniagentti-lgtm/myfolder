package io.github.joonaduuniagentti.myfolder.core.tasks

import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TaskCalendarTest {
    private val today = LocalDate.of(2026, 12, 22)

    private fun task(id: String, due: LocalDate?, time: String? = null, done: Boolean = false) =
        Task(id, "l", id, done = done, due = due, time = time?.let { LocalTime.parse(it) })

    private fun board(vararg tasks: Task) = Board(listOf(TaskView("v", "V")), listOf(TaskList("l", "Koti", 1, "v", tasks = tasks.toList())), emptyList(), 1)

    @Test
    fun whatIsOnEachDay() {
        val items = TaskCalendar.items(
            board(
                task("eilinen", today.minusDays(1)), task("vanha", today.minusDays(3), "10:00"), task("tänään b", today), task("tänään a", today),
                task("myöhemmin", today, "15:00"), task("aiemmin", today, "09:15"), task("tehty", today, done = true), task("päivätön", null),
                task("yöllä", today, "23:50"),
            ),
        )
        assertEquals(listOf("vanha", "eilinen"), TaskCalendar.overdue(items, today).map { it.title })
        val days = TaskCalendar.days(items, today, 2)
        assertEquals(listOf("tänään a", "tänään b"), days[0].allDay.map { it.title })
        assertEquals(listOf("aiemmin", "myöhemmin", "yöllä"), days[0].timed.map { it.title })
        assertEquals(listOf("yöllä"), days[1].timed.map { it.title }) // goes on past midnight
        assertEquals("Lista: Koti", items[0].source)
        assertEquals(LocalDate.of(2026, 12, 21), TaskCalendar.monday(today))
        assertEquals(LocalDate.of(2026, 12, 21), TaskCalendar.monday(LocalDate.of(2026, 12, 27)))
        assertEquals(53, TaskCalendar.week(LocalDate.of(2026, 12, 31)))
    }

    @Test
    fun thoseAtTheSameTimeAreSideBySide() {
        val items = TaskCalendar.items(
            board(task("a", today, "10:00"), task("b", today, "10:15"), task("c", today, "10:35"), task("d", today, "12:00"), task("e", today, "23:59")),
        )
        val blocks = TaskCalendar.blocks(TaskCalendar.days(items, today, 1)[0]).associateBy { it.item.title }
        assertEquals(listOf(0, 1, 0), listOf("a", "b", "c").map { blocks[it]!!.column })
        assertEquals(listOf(2, 2, 2, 1, 1), listOf("a", "b", "c", "d", "e").map { blocks[it]!!.columns })
        assertTrue(blocks.values.all { it.bottom <= 24 * 60 && it.bottom - it.top >= 30 })
    }
}
