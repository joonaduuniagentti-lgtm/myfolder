package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.joonaduuniagentti.myfolder.core.tasks.CalendarDay
import io.github.joonaduuniagentti.myfolder.core.tasks.CalendarItem
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskCalendar
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskDates
import java.time.DayOfWeek
import java.time.LocalDate

private val HOUR = 46.dp
private val HOURS_WIDTH = 54.dp

/** The tasks that have a day: a week at a time on a wide window, or a list of days. */
@Composable
internal fun TasksCalendar(ui: TasksUi, wide: Boolean) {
    val week = wide && ui.week
    val from = if (week) TaskCalendar.monday(ui.from) else ui.from
    val count = if (week) 7 else TaskCalendar.AGENDA_DAYS
    val items = remember(ui.board) { TaskCalendar.items(ui.board) }
    val side = if (wide) 28.dp else 20.dp
    Column(Modifier.fillMaxSize()) {
        val last = from.plusDays(count - 1L)
        Row(Modifier.fillMaxWidth().padding(start = side - 8.dp, end = side, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconBtn(Icons.Previous, "Edelliset") { ui.from = from.minusDays(count.toLong()) }
            Btn("Tänään") { ui.from = ui.today }
            IconBtn(Icons.Forward, "Seuraavat") { ui.from = from.plusDays(count.toLong()) }
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                val month = TaskCalendar.months[from.monthValue - 1]
                Txt(if (from.month == last.month || !week) "$month ${from.year}" else "$month–${TaskCalendar.months[last.monthValue - 1]} ${last.year}", style = Look.type.strong, maxLines = 1)
                val range = "${from.dayOfMonth}.${if (from.month == last.month) "" else "${from.monthValue}."}–${last.dayOfMonth}.${last.monthValue}."
                Txt(if (week) "Viikko ${TaskCalendar.week(from)}, $range" else range, style = Look.type.small, color = Look.colors.muted, maxLines = 1)
            }
            if (wide) Segments(listOf("Viikko", "Lista"), if (week) 0 else 1) { ui.showWeek(it == 0) }
        }
        if (week) WeekGrid(ui, TaskCalendar.days(items, from, 7)) else Agenda(ui, items, from, wide)
    }
}

// ---------------------------------------------------------------------- the list of days

@Composable
private fun Agenda(ui: TasksUi, items: List<CalendarItem>, from: LocalDate, wide: Boolean) {
    val today = ui.today
    val overdue = if (from == today) TaskCalendar.overdue(items, today) else emptyList()
    val days = TaskCalendar.days(items, from, TaskCalendar.AGENDA_DAYS).filter { !it.isEmpty || it.date == today }
    Column(
        // A new stretch of days begins from its top.
        Modifier.fillMaxSize().verticalScroll(remember(from) { androidx.compose.foundation.ScrollState(0) }).padding(start = if (wide) 28.dp else 20.dp, end = if (wide) 28.dp else 20.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (overdue.isNotEmpty()) {
            Txt("Myöhässä", Modifier.padding(top = 6.dp), Look.type.section, Look.colors.danger)
            for (item in overdue) key("o" + item.taskId) { AgendaItem(ui, item, TaskDates.show(item.start.toLocalDate(), today) + if (item.allDay) "" else " " + TaskDates.show(item.start.toLocalTime())) }
        }
        for (day in days) {
            key(day.date) {
                val relative = if (day.date == today) "Tänään" else if (day.date == today.plusDays(1)) "Huomenna" else null
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt(relative ?: TaskDates.longName(day.date).replaceFirstChar { it.uppercase() }, style = Look.type.section, color = if (day.date == today) Look.colors.phone else Look.colors.text)
                    Txt((if (relative != null) TaskDates.shortName(day.date) + " " else "") + "${day.date.dayOfMonth}.${day.date.monthValue}.", style = Look.type.small, color = Look.colors.muted)
                }
                if (day.isEmpty) Hint("Ei tehtäviä tälle päivälle.")
                for (item in day.allDay) key("a" + item.taskId) { AgendaItem(ui, item, "") }
                for (item in day.timed) key("t" + item.taskId) { AgendaItem(ui, item, if (item.start.toLocalDate() == day.date) TaskDates.show(item.start.toLocalTime()) else "…") }
            }
        }
        if (days.isEmpty()) Hint("Ei tehtäviä näille päiville.", Modifier.padding(top = 10.dp))
        Btn("Näytä seuraavat 2 viikkoa", Modifier.padding(top = 12.dp)) { ui.from = from.plusDays(TaskCalendar.AGENDA_DAYS.toLong()) }
        Hint("Kalenterissa näkyvät tehtävät, joilla on päivä. Napauta tehtävää, niin pääset sen listaan.", Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun AgendaItem(ui: TasksUi, item: CalendarItem, time: String) {
    val colors = Look.colors
    val color = tone(item.color)
    val shape = RoundedCornerShape(13.dp)
    Row(
        Modifier.fillMaxWidth().widthIn(max = 720.dp).clip(shape).background(colors.panel).border(1.dp, colors.line, shape).clickable(role = Role.Button) { ui.reveal(item.taskId) }
            .heightIn(min = 54.dp).padding(start = 4.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TaskCircle(done = false, color, item.title.lineSequence().first().take(80)) { ui.toggle(item.taskId) }
        Column(Modifier.weight(1f)) {
            Txt(item.title, maxLines = 2)
            Txt(item.source, style = Look.type.small, color = colors.muted, maxLines = 1)
        }
        if (time.isNotEmpty()) Txt(time, Modifier.padding(start = 10.dp), Look.type.small.copy(fontWeight = Look.type.strong.fontWeight), color, maxLines = 1)
    }
}

// ---------------------------------------------------------------------- the week

@Composable
private fun WeekGrid(ui: TasksUi, days: List<CalendarDay>) {
    val colors = Look.colors
    val now = ui.now
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    val thisWeek = days.any { it.date == ui.today }
    LaunchedEffect(days.first().date) {
        // From the morning, or in the evening so that the present moment is in sight.
        val hour = if (now.hour >= 16 && thisWeek) now.hour - 5 else 7
        scroll.scrollTo(with(density) { (HOUR * maxOf(7, hour) - 8.dp).roundToPx() })
    }

    fun weekend(day: LocalDate) = day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, bottom = 22.dp).clip(shape).background(colors.panel).border(1.dp, colors.line, shape)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
            Spacer(Modifier.width(HOURS_WIDTH))
            for (day in days) {
                val here = day.date == ui.today
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    Txt(TaskDates.shortName(day.date), style = Look.type.small, color = colors.muted)
                    Box(Modifier.size(28.dp).clip(CircleShape).background(if (here) colors.phone else Color.Transparent), contentAlignment = Alignment.Center) {
                        Txt("${day.date.dayOfMonth}", style = Look.type.strong, color = if (here) colors.onAccent else if (weekend(day.date)) colors.muted else colors.text)
                    }
                }
            }
        }
        if (days.any { it.allDay.isNotEmpty() }) {
            Row(Modifier.fillMaxWidth().heightIn(max = 170.dp).verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
                Txt("Päivän aikana", Modifier.width(HOURS_WIDTH).padding(start = 8.dp, top = 4.dp), Look.type.tiny, colors.muted, maxLines = 2)
                for (day in days) {
                    Column(Modifier.weight(1f).padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        for (item in day.allDay) key(item.taskId) { Block(ui, item, Modifier.fillMaxWidth(), time = false) }
                    }
                }
            }
        }
        Divider()
        Row(Modifier.fillMaxSize().verticalScroll(scroll).height(HOUR * 24)) {
            Box(Modifier.width(HOURS_WIDTH).fillMaxHeight()) {
                for (hour in 1..23) Txt("$hour.00", Modifier.padding(start = 10.dp).offset(y = HOUR * hour - 8.dp), Look.type.tiny, colors.muted)
            }
            for (day in days) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().background(if (weekend(day.date)) lerp(colors.panel, colors.background, 0.45f) else Color.Transparent)) {
                    Spacer(Modifier.width(1.dp).fillMaxHeight().background(colors.line))
                    for (hour in 1..23) Spacer(Modifier.offset(y = HOUR * hour).fillMaxWidth().height(1.dp).background(colors.line.copy(alpha = 0.55f)))
                    for (block in TaskCalendar.blocks(day)) {
                        key(block.item.taskId) {
                            val width = (maxWidth - 3.dp) / block.columns
                            Block(
                                ui, block.item,
                                Modifier.offset(x = 2.dp + width * block.column, y = HOUR * (block.top / 60f)).width(width - 2.dp).height(HOUR * ((block.bottom - block.top) / 60f) - 1.dp), time = true,
                            )
                        }
                    }
                    if (day.date == ui.today) {
                        val y = HOUR * ((now.hour * 60 + now.minute) / 60f)
                        Spacer(Modifier.offset(y = y).fillMaxWidth().height(2.dp).background(colors.phone))
                        Spacer(Modifier.offset(x = (-3).dp, y = y - 3.dp).size(8.dp).clip(CircleShape).background(colors.phone))
                    }
                }
            }
        }
    }
}

@Composable
private fun Block(ui: TasksUi, item: CalendarItem, modifier: Modifier, time: Boolean) {
    val color = tone(item.color)
    val shape = RoundedCornerShape(7.dp)
    Row(
        modifier.clip(shape).background(lerp(Look.colors.panel, color, 0.24f)).clickable(role = Role.Button) { ui.reveal(item.taskId) }.heightIn(min = 20.dp).padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Spacer(Modifier.width(3.dp).height(20.dp).background(color))
        Txt((if (time) TaskDates.show(item.start.toLocalTime()) + " " else "") + item.title.lineSequence().first(), Modifier.weight(1f), Look.type.tiny.copy(fontWeight = null), maxLines = 1)
    }
}
