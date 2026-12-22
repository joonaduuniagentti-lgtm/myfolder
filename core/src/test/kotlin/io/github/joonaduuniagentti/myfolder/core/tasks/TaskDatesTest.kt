package io.github.joonaduuniagentti.myfolder.core.tasks

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TaskDatesTest {
    // A Tuesday.
    private val now = LocalDateTime.of(2026, 12, 22, 13, 30)
    private val today = now.toLocalDate()

    private fun check(raw: String, text: String, due: LocalDate?, time: String? = null, repeat: Repeat? = null) {
        val parsed = TaskDates.parse(raw, now)
        assertEquals(text, parsed.text, raw)
        assertEquals(due, parsed.due, raw)
        assertEquals(time?.let { LocalTime.parse(it) }, parsed.time, raw)
        assertEquals(repeat, parsed.repeat, raw)
    }

    private fun d(month: Int, day: Int, year: Int = 2026) = LocalDate.of(year, month, day)

    @Test
    fun marksOfADay() {
        check("Osta maitoa", "Osta maitoa", null)
        check("Osta maitoa @tänään", "Osta maitoa", today)
        check("Osta @Huomenna maitoa", "Osta maitoa", d(12, 23))
        check("@ylihuomenna Osta maitoa", "Osta maitoa", d(12, 24))
        check("Palaveri @ensviikko", "Palaveri", d(12, 28))
        check("Palaveri @pe", "Palaveri", d(12, 25))
        check("Palaveri @perjantai", "Palaveri", d(12, 25))
        check("Palaveri @perj", "Palaveri", d(12, 25))
        check("Palaveri @ti", "Palaveri", d(12, 29)) // today is a Tuesday: the next one
        check("Lasku @12.10.", "Lasku", d(10, 12, 2027)) // passed this year
        check("Lasku @31.12.", "Lasku", d(12, 31))
        check("Lasku @31.12", "Lasku", d(12, 31))
        check("Lasku @1.2.28", "Lasku", d(2, 1, 2028))
        check("Lasku @1.2.2025", "Lasku", d(2, 1, 2025))
        check("Lasku @31.2.", "Lasku @31.2.", null)
        check("Soita @+3", "Soita", d(12, 25))
        check("Soita @+2vk", "Soita", d(1, 5, 2027))
        check("Kysy @matti", "Kysy @matti", null)
        check("Kirjoita maija@posti.fi @huomenna", "Kirjoita maija@posti.fi", d(12, 23))
        check("@matti lupasi @pe", "@matti lupasi", d(12, 25))
    }

    @Test
    fun marksOfATime() {
        check("Lääkäri @14:30", "Lääkäri", today, "14:30")
        check("Lääkäri @13:30", "Lääkäri", d(12, 23), "13:30") // this minute has come already
        check("Lääkäri @9:05", "Lääkäri", d(12, 23), "09:05")
        check("Lääkäri @klo15", "Lääkäri", today, "15:00")
        check("Lääkäri @klo15.45", "Lääkäri", today, "15:45")
        check("Lääkäri @pe 14:00", "Lääkäri", d(12, 25), "14:00")
        check("Lääkäri @pe klo 14", "Lääkäri", d(12, 25), "14:00")
        check("Lääkäri @pe 14.15 hammas", "Lääkäri hammas", d(12, 25), "14:15")
        check("Lääkäri @25:00", "Lääkäri @25:00", null)
        check("Osta @huomenna 3 maitoa", "Osta 3 maitoa", d(12, 23))
        assertTrue(TaskDates.parse("x @14:00", now).dayFromTime)
        assertFalse(TaskDates.parse("x @pe 14:00", now).dayFromTime)
    }

    @Test
    fun marksOfRepeating() {
        check("Lääke @päivittäin", "Lääke", today, null, Repeat.DAILY)
        check("Lääke @päivittäin 8:00", "Lääke", today, "08:00", Repeat.DAILY)
        check("Palaveri @joka ma klo 9", "Palaveri", d(12, 28), "09:00", Repeat.WEEKLY)
        check("Palaveri @joka tiistai", "Palaveri", today, null, Repeat.WEEKLY)
        check("Vuokra @joka kuu", "Vuokra", today, null, Repeat.MONTHLY)
        check("Vuokra @kuukausittain @1.1.", "Vuokra", d(1, 1, 2027), null, Repeat.MONTHLY)
        check("Palaveri @joka ma @1.1.", "Palaveri", d(12, 28), null, Repeat.WEEKLY)
        check("Työ @arkisin", "Työ", today, null, Repeat.WEEKDAYS)
        check("Vero @vuosittain", "Vero", today, null, Repeat.YEARLY)
        check("Vie @joka roska", "Vie @joka roska", null)
        assertEquals(d(12, 28), TaskDates.parse("x @arkisin", LocalDateTime.of(2026, 12, 26, 9, 0)).due)
    }

    @Test
    fun severalLinesStay() {
        check("Kauppa\nmaito\nleipä @huomenna", "Kauppa\nmaito\nleipä", d(12, 23))
        check("Kauppa @huomenna\nmaito", "Kauppa\nmaito", d(12, 23))
    }

    @Test
    fun nextTimes() {
        assertEquals(d(12, 23), TaskDates.next(d(12, 22), Repeat.DAILY, today))
        assertEquals(today, TaskDates.next(d(12, 1), Repeat.DAILY, today)) // missed ones are not made one by one
        assertEquals(d(12, 28), TaskDates.next(d(12, 25), Repeat.WEEKDAYS, today))
        assertEquals(d(12, 29), TaskDates.next(d(12, 15), Repeat.WEEKLY, d(12, 23)))
        assertEquals(d(2, 28, 2027), TaskDates.next(d(1, 31, 2027), Repeat.MONTHLY, d(1, 31, 2027)))
        assertEquals(d(3, 31, 2027), TaskDates.next(d(1, 31, 2027), Repeat.MONTHLY, d(3, 5, 2027)))
        assertEquals(d(2, 28, 2029), TaskDates.next(d(2, 29, 2028), Repeat.YEARLY, d(3, 1, 2028)))
        assertEquals(d(12, 23), TaskDates.next(null, Repeat.DAILY, today))
    }

    @Test
    fun howDatesAreShown() {
        assertEquals("Tänään", TaskDates.show(today, today))
        assertEquals("Huomenna 9.05", TaskDates.show(d(12, 23), LocalTime.of(9, 5), today))
        assertEquals("Eilen", TaskDates.show(d(12, 21), today))
        assertEquals("pe 25.12.", TaskDates.show(d(12, 25), today))
        assertEquals("1.2.2027", TaskDates.show(d(2, 1, 2027), today))
        assertEquals(Urgency.OVERDUE, TaskDates.urgency(d(12, 21), null, now))
        assertEquals(Urgency.OVERDUE, TaskDates.urgency(today, LocalTime.of(13, 0), now))
        assertEquals(Urgency.TODAY, TaskDates.urgency(today, null, now))
        assertEquals(Urgency.SOON, TaskDates.urgency(d(12, 24), null, now))
        assertEquals(Urgency.LATER, TaskDates.urgency(d(12, 25), null, now))
        assertNull(TaskDates.day("kissa", today))
        assertEquals(LocalTime.of(14, 30), TaskDates.clock("14.30"))
        assertEquals(LocalTime.of(14, 30), TaskDates.clock(" 1430 "))
        assertEquals(LocalTime.of(9, 0), TaskDates.clock("9"))
        assertEquals(LocalTime.of(9, 5), TaskDates.clock("905"))
        assertNull(TaskDates.clock("24:00"))
        assertNull(TaskDates.clock(""))
    }
}
