package io.github.joonaduuniagentti.myfolder.core.tasks

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/** How a task repeats. [key] is what is stored, the same as in the old "Tehtävät" app. */
enum class Repeat(val key: String, val label: String) {
    DAILY("daily", "Päivittäin"),
    WEEKDAYS("weekdays", "Arkisin"),
    WEEKLY("weekly", "Viikoittain"),
    MONTHLY("monthly", "Kuukausittain"),
    YEARLY("yearly", "Vuosittain"),
    ;

    companion object {
        fun of(key: String?): Repeat? = entries.firstOrNull { it.key == key }
    }
}

/** How a date is shown: it tells at a glance whether there is a hurry. */
enum class Urgency { OVERDUE, TODAY, SOON, LATER }

/**
 * The dates of the tasks: what is written after "@" in a task ("@pe 14:00", "@huomenna",
 * "@joka ma"), when a repeating task comes next, and how a date is shown. The rules are those
 * of the old "Tehtävät" app.
 */
object TaskDates {
    /** What was written: the [text] without its "@" marks, and what the marks said. */
    class Parsed(
        val text: String,
        val due: LocalDate?,
        val time: LocalTime?,
        val repeat: Repeat?,
        /** Only a time was given, and [due] is the day it comes next. It does not move a task that has a day. */
        val dayFromTime: Boolean,
    )

    private val short = listOf("su", "ma", "ti", "ke", "to", "pe", "la")
    private val long = listOf("sunnuntai", "maanantai", "tiistai", "keskiviikko", "torstai", "perjantai", "lauantai")

    /** Sunday is 0, as in the lists above. */
    private fun number(day: LocalDate): Int = day.dayOfWeek.value % 7

    fun shortName(day: LocalDate): String = short[number(day)]

    fun longName(day: LocalDate): String = long[number(day)]

    private fun weekday(word: String): Int {
        val exact = short.indexOf(word)
        return if (exact >= 0) exact else long.indexOfFirst { it == word || word.length >= 3 && it.startsWith(word) }
    }

    private val ahead = Regex("""^\+(\d{1,3})(vk|v)?$""")
    private val dayAndMonth = Regex("""^(\d{1,2})\.(\d{1,2})\.?(\d{2}|\d{4})?$""")

    /** "huomenna", "pe", "12.10.", "+3" and the like; null if it is not a day. */
    fun day(word: String, today: LocalDate): LocalDate? {
        val token = word.lowercase()
        when (token) {
            "tänään", "tanaan", "tän", "nyt" -> return today
            "huomenna", "huom", "hu" -> return today.plusDays(1)
            "ylihuomenna", "ylihuom" -> return today.plusDays(2)
            "ensviikko", "ens.vk", "ensvk" -> return nextMonday(today)
        }
        ahead.find(token)?.let { return today.plusDays(it.groupValues[1].toLong() * if (it.groupValues[2].isEmpty()) 1 else 7) }
        val weekday = weekday(token)
        if (weekday >= 0) return today.plusDays((((weekday - number(today) + 7) % 7).takeIf { it != 0 } ?: 7).toLong())
        val match = dayAndMonth.find(token) ?: return null
        var year = match.groupValues[3].toIntOrNull() ?: today.year
        if (year < 100) year += 2000
        val date = date(year, match.groupValues[2].toInt(), match.groupValues[1].toInt()) ?: return null
        // Without a year, a day that has passed means next year.
        return if (match.groupValues[3].isEmpty() && date < today) date(year + 1, date.monthValue, date.dayOfMonth) else date
    }

    private fun date(year: Int, month: Int, day: Int): LocalDate? = try {
        LocalDate.of(year, month, day)
    } catch (_: java.time.DateTimeException) {
        null
    }

    fun nextMonday(today: LocalDate): LocalDate = today.plusDays((((1 - number(today) + 7) % 7).takeIf { it != 0 } ?: 7).toLong())

    private fun time(hours: String, minutes: String): LocalTime? {
        val h = hours.toIntOrNull() ?: return null
        val m = if (minutes.isEmpty()) 0 else minutes.toIntOrNull() ?: return null
        return if (h > 23 || m > 59) null else LocalTime.of(h, m)
    }

    /** A time as people write it: "14:30", "14.30", "1430" or just "9". Null if it is not one. */
    fun clock(text: String): LocalTime? {
        val match = Regex("""^(\d{1,2})(?:[:.]?(\d{2}))?$""").find(text.trim()) ?: return null
        return time(match.groupValues[1], match.groupValues[2])
    }

    private val simpleRepeats = mapOf(
        "päivittäin" to Repeat.DAILY, "paivittain" to Repeat.DAILY, "joka päivä" to Repeat.DAILY, "joka paiva" to Repeat.DAILY,
        "arkisin" to Repeat.WEEKDAYS, "joka arkipäivä" to Repeat.WEEKDAYS, "joka arkipaiva" to Repeat.WEEKDAYS,
        "viikoittain" to Repeat.WEEKLY, "joka viikko" to Repeat.WEEKLY,
        "kuukausittain" to Repeat.MONTHLY, "joka kuu" to Repeat.MONTHLY, "joka kuukausi" to Repeat.MONTHLY,
        "vuosittain" to Repeat.YEARLY, "joka vuosi" to Repeat.YEARLY,
    )
    private val everyDay = Regex("""^joka (\S+)$""")

    private fun repeat(phrase: String, today: LocalDate): Pair<Repeat, LocalDate>? {
        val words = phrase.lowercase().replace(Regex("""\s+"""), " ").trim()
        simpleRepeats[words]?.let { found ->
            var due = today
            if (found == Repeat.WEEKDAYS) while (isWeekend(due)) due = due.plusDays(1)
            return found to due
        }
        val weekday = everyDay.find(words)?.let { weekday(it.groupValues[1]) } ?: return null
        return if (weekday < 0) null else Repeat.WEEKLY to today.plusDays(((weekday - number(today) + 7) % 7).toLong())
    }

    private fun isWeekend(day: LocalDate) = day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY

    private const val TIME_AFTER = """(?:\s+klo\s*(\d{1,2})(?:[:.](\d{2}))?|\s+(\d{1,2})[:.](\d{2}))?"""
    private val repeatMark = Regex(
        """(^|\s)@(joka\s+\S+|päivittäin|paivittain|arkisin|viikoittain|kuukausittain|vuosittain)$TIME_AFTER(?=\s|$)""", RegexOption.IGNORE_CASE,
    )
    private val dayMark = Regex("""(^|\s)@(\S+)$TIME_AFTER(?=\s|$)""", RegexOption.IGNORE_CASE)
    private val timeWord = listOf(Regex("""^klo(\d{1,2})(?:[:.](\d{2}))?$"""), Regex("""^(\d{1,2}):(\d{2})$"""))

    /** Reads the "@" marks of a task: "Soita asiakkaalle @pe 14:00", "Viikkopalaveri @joka ma klo 9", "Lääkäri @14:30". */
    fun parse(raw: String, now: LocalDateTime): Parsed {
        val today = now.toLocalDate()
        var rest = raw
        var due: LocalDate? = null
        var time: LocalTime? = null
        var repeat: Repeat? = null
        var onWeekday = false // "@joka ma": the day is a part of the repeating
        fun cut(match: MatchResult) {
            rest = (rest.substring(0, match.range.first) + " " + rest.substring(match.range.last + 1)).replace(Regex("""[ \t]{2,}"""), " ").replace(" \n", "\n")
        }
        fun timeIn(match: MatchResult): LocalTime? {
            val g = match.groupValues
            return if (g[3].isEmpty() && g[5].isEmpty()) null else time(g[3].ifEmpty { g[5] }, g[4].ifEmpty { g[6] })
        }

        repeatMark.find(rest)?.let { match ->
            repeat(match.groupValues[2], today)?.let { (found, first) ->
                repeat = found
                due = first
                onWeekday = found == Repeat.WEEKDAYS || everyDay.find(match.groupValues[2].lowercase())?.let { weekday(it.groupValues[1]) >= 0 } == true
                time = timeIn(match)
                cut(match)
            }
        }
        var from = 0
        while (true) {
            val match = dayMark.find(rest, from) ?: break
            val word = match.groupValues[2]
            val clock = timeWord.firstNotNullOfOrNull { it.find(word.lowercase()) }
            if (clock != null && time == null) {
                val found = time(clock.groupValues[1], clock.groupValues[2])
                if (found != null) {
                    time = found
                    cut(match)
                    break
                }
            }
            val found = day(word, today)
            if (found != null) {
                if (!onWeekday) due = found // "@kuukausittain @1.2." begins on that day
                if (time == null) time = timeIn(match)
                cut(match)
                break
            }
            from = match.range.last + 1
        }
        val dayFromTime = time != null && due == null
        // Only a time: today, or tomorrow if the time has already passed.
        if (dayFromTime) due = if (time!! <= now.toLocalTime().truncatedTo(ChronoUnit.MINUTES)) today.plusDays(1) else today
        return Parsed(rest.trim(), due, time, repeat, dayFromTime)
    }

    /** When a repeating task comes next: always today or later. */
    fun next(due: LocalDate?, repeat: Repeat, today: LocalDate): LocalDate {
        val start = due ?: today
        var steps = 1L
        var day = start
        while (true) {
            day = when (repeat) {
                Repeat.DAILY -> start.plusDays(steps)
                Repeat.WEEKDAYS -> {
                    var next = day.plusDays(1)
                    while (isWeekend(next)) next = next.plusDays(1)
                    next
                }
                Repeat.WEEKLY -> start.plusWeeks(steps)
                // From the first day each time, so that the 31st does not turn into the 28th for good.
                Repeat.MONTHLY -> start.plusMonths(steps)
                Repeat.YEARLY -> start.plusYears(steps)
            }
            if (day >= today) return day
            steps++
        }
    }

    /** "Tänään", "Huomenna", "pe 25.12." and so on. */
    fun show(due: LocalDate, today: LocalDate): String = when (ChronoUnit.DAYS.between(today, due)) {
        0L -> "Tänään"
        1L -> "Huomenna"
        -1L -> "Eilen"
        else -> {
            val date = "${due.dayOfMonth}.${due.monthValue}."
            if (due.year != today.year && ChronoUnit.DAYS.between(today, due) !in 2..6) "$date${due.year}" else "${shortName(due)} $date"
        }
    }

    fun show(time: LocalTime): String = "${time.hour}.${time.minute.toString().padStart(2, '0')}"

    fun show(due: LocalDate, time: LocalTime?, today: LocalDate): String = show(due, today) + if (time == null) "" else " " + show(time)

    fun urgency(due: LocalDate, time: LocalTime?, now: LocalDateTime): Urgency {
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), due)
        return when {
            days < 0 || time != null && due.atTime(time) < now -> Urgency.OVERDUE
            days == 0L -> Urgency.TODAY
            days <= 2 -> Urgency.SOON
            else -> Urgency.LATER
        }
    }
}
