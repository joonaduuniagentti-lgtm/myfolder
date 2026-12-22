package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.joonaduuniagentti.myfolder.core.tasks.Board
import io.github.joonaduuniagentti.myfolder.core.tasks.Repeat
import io.github.joonaduuniagentti.myfolder.core.tasks.Task
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskCalendar
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskDates
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskList
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.roundToInt

/** Whatever menu or question is open in the tasks. */
@Composable
internal fun TaskMenus(ui: TasksUi, actions: AppActions, wide: Boolean, origin: Anchor) {
    val menu = ui.menu ?: return
    // Something that the menu is about may vanish while it is open: it was deleted on the other device.
    when (menu) {
        is TaskMenu.OfList -> ui.board.list(menu.listId)?.let { Beside(ui, menu, wide, origin) { ListMenu(ui, it, menu) } }
        is TaskMenu.MoveList -> ui.board.list(menu.listId)?.let { list ->
            Beside(ui, menu, wide, origin) {
                MenuTitle("Siirrä näkymään")
                for (view in ui.board.views) if (view.id != list.viewId) MenuItem(view.name) { ui.moveListTo(list.id, view) }
            }
        }
        is TaskMenu.Views -> Beside(ui, menu, wide, origin) { ViewsMenu(ui, menu, wide) }
        is TaskMenu.RenameView -> Beside(ui, menu, wide, origin) { key(menu) { RenameView(ui, menu) } }
        is TaskMenu.Schedule -> ui.board.task(menu.taskId)?.let { Beside(ui, menu, wide, origin, broad = true) { Schedule(ui, it, menu, wide) } }
        is TaskMenu.DeleteList -> ui.board.list(menu.listId)?.let { list ->
            Overlay({ ui.menu = null }) {
                Txt("Poistetaanko lista ${list.name.ifBlank { "Nimetön" }}?", style = Look.type.section)
                Txt("Listan ${list.tasks.size} tehtävää poistetaan molemmista laitteista. Voit palauttaa ne 30 päivän ajan: Asetukset, Tehtävät, Poistetut.")
                Buttons {
                    Btn("Poista lista", kind = ButtonKind.DANGER) { ui.deleteList(list) }
                    Btn("Peruuta") { ui.menu = null }
                }
            }
        }
        is TaskMenu.DeleteView -> ui.board.views.firstOrNull { it.id == menu.viewId }?.let { view ->
            val lists = ui.board.listsOf(view.id)
            Overlay({ ui.menu = null }) {
                Txt("Poistetaanko näkymä ${view.name}?", style = Look.type.section)
                Txt(
                    (if (lists.size == 1) "Näkymän lista poistetaan tehtävineen" else "Näkymän ${lists.size} listaa poistetaan kaikkine tehtävineen") +
                        " molemmista laitteista. Voit palauttaa ne 30 päivän ajan: Asetukset, Tehtävät, Poistetut.",
                )
                Buttons {
                    Btn("Poista näkymä", kind = ButtonKind.DANGER) { ui.deleteView(view) }
                    Btn("Peruuta") { ui.menu = null }
                }
            }
        }
        is TaskMenu.Help -> Overlay({ ui.menu = null }) { Help(ui, actions, wide) }
    }
}

/** A menu beside what opened it where there is room, and at the bottom of a narrow screen, near the thumb. */
@Composable
private fun Beside(ui: TasksUi, menu: TaskMenu, wide: Boolean, origin: Anchor, broad: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val colors = Look.colors
    val close by rememberUpdatedState { ui.menu = null }
    if (!wide) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).pointerInput(Unit) { detectTapGestures { close() } }.imePadding(), contentAlignment = Alignment.BottomCenter) {
            val shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
            Column(
                Modifier.padding(top = 24.dp).fillMaxWidth().clip(shape).background(colors.panel).border(1.dp, colors.line, shape).pointerInput(Unit) { detectTapGestures { } }
                    .verticalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp), content = content,
            )
        }
        return
    }
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { close() } }) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier.layout { measurable, room ->
                val margin = 12.dp.roundToPx()
                val placeable = measurable.measure(Constraints(maxWidth = room.maxWidth - 2 * margin, maxHeight = room.maxHeight - 2 * margin))
                val gap = 6.dp.roundToPx()
                val x = (menu.anchor.left - origin.rect.left).roundToInt()
                val below = (menu.anchor.bottom - origin.rect.top).roundToInt() + gap
                val above = (menu.anchor.top - origin.rect.top).roundToInt() - gap - placeable.height
                val fits = below + placeable.height <= room.maxHeight - margin
                val y = if (fits || above < margin) below else above
                layout(room.maxWidth, room.maxHeight) {
                    placeable.place(x.coerceIn(margin, maxOf(margin, room.maxWidth - margin - placeable.width)), y.coerceIn(margin, maxOf(margin, room.maxHeight - margin - placeable.height)))
                }
            }.widthIn(min = 230.dp, max = if (broad) 664.dp else 330.dp).clip(shape).background(colors.panel).border(1.dp, colors.line, shape).pointerInput(Unit) { detectTapGestures { } }
                .verticalScroll(rememberScrollState()).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp), content = content,
        )
    }
}

@Composable
private fun MenuTitle(text: String) = Txt(text, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), Look.type.small.copy(fontWeight = Look.type.strong.fontWeight), Look.colors.muted)

@Composable
private fun MenuItem(label: String, danger: Boolean = false, enabled: Boolean = true, icon: ImageVector? = null, trailing: String = "", onClick: () -> Unit) {
    val color = if (danger) Look.colors.danger else Look.colors.text
    Row(
        Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.4f).clip(RoundedCornerShape(10.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 42.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (icon != null) Glyph(icon, color, 17.dp)
        Txt(label, Modifier.weight(1f, fill = false), color = color, maxLines = 2)
        if (trailing.isNotEmpty()) Txt(trailing, style = Look.type.small, color = Look.colors.muted, maxLines = 1)
    }
}

/** The colours to choose from, in one row however narrow the place is. */
@Composable
internal fun Swatches(chosen: Int, modifier: Modifier = Modifier, onChoose: (Int) -> Unit) {
    Row(modifier.fillMaxWidth().widthIn(max = 400.dp)) {
        for ((index, color) in Board.COLORS.withIndex()) {
            Box(
                Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.RadioButton) { onChoose(color) }.semantics {
                    contentDescription = "Väri ${index + 1}"
                    selected = color == chosen
                },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(32.dp).border(2.dp, if (color == chosen) Look.colors.text else Color.Transparent, CircleShape), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(22.dp).clip(CircleShape).background(tone(color)))
                }
            }
        }
    }
}

@Composable
private fun ListMenu(ui: TasksUi, list: TaskList, menu: TaskMenu) {
    Swatches(list.color, Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
        ui.menu = null
        ui.store.setListColor(list.id, it)
    }
    Divider(Modifier.padding(vertical = 6.dp))
    MenuItem("Nimeä uudelleen") {
        ui.menu = null
        ui.startRename(list.id)
    }
    val place = ui.lists.indexOfFirst { it.id == list.id }
    if (place > 0) MenuItem("Siirrä vasemmalle") {
        ui.menu = null
        ui.nudgeList(list.id, -1)
    }
    if (place in 0 until ui.lists.size - 1) MenuItem("Siirrä oikealle") {
        ui.menu = null
        ui.nudgeList(list.id, 1)
    }
    if (ui.board.views.size > 1) MenuItem("Siirrä näkymään…") { ui.menu = TaskMenu.MoveList(list.id, menu.anchor) }
    MenuItem(if (list.groupByTag) "Lopeta niputus tägeittäin" else "Niputa tägeittäin") {
        ui.menu = null
        ui.store.setGroupByTag(list.id, !list.groupByTag)
    }
    MenuItem(if (list.showDone) "Piilota valmiit" else "Näytä valmiit") {
        ui.menu = null
        ui.store.setShowDone(list.id, !list.showDone)
    }
    val done = list.tasks.count { it.done }
    MenuItem("Poista valmiit ($done)", enabled = done > 0) { ui.clearDone(list) }
    MenuItem("Poista lista", danger = true) { ui.askDeleteList(list) }
}

@Composable
private fun ViewsMenu(ui: TasksUi, menu: TaskMenu, wide: Boolean) {
    MenuTitle("Näkymät")
    for (view in ui.board.views) {
        val here = view.id == ui.view.id
        val lists = ui.board.listsOf(view.id).size
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (here) Look.colors.raised else Color.Transparent)
                .clickable(role = Role.RadioButton) { ui.showView(view.id) }.semantics { selected = here }.heightIn(min = 42.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Txt(view.name, Modifier.weight(1f), if (here) Look.type.strong else Look.type.body, maxLines = 1)
            Txt(if (lists == 1) "1 lista" else "$lists listaa", style = Look.type.small, color = Look.colors.muted)
        }
    }
    Divider(Modifier.padding(vertical = 6.dp))
    MenuItem("Uusi näkymä", icon = Icons.Plus) { ui.addView(menu.anchor) }
    MenuItem("Nimeä uudelleen") { ui.menu = TaskMenu.RenameView(ui.view.id, menu.anchor, ui.view.name) }
    if (ui.board.views.size > 1) MenuItem("Poista tämä näkymä", danger = true) { ui.menu = TaskMenu.DeleteView(ui.view.id) }
    Divider(Modifier.padding(vertical = 6.dp))
    if (ui.store.canUndo) MenuItem("Kumoa edellinen muutos", icon = Icons.Undo) {
        ui.menu = null
        ui.undo()
    }
    MenuItem("Ohje", trailing = if (wide) "F1" else "") { ui.menu = TaskMenu.Help() }
}

@Composable
private fun RenameView(ui: TasksUi, menu: TaskMenu.RenameView) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        requester.requestFocus()
    }
    MenuTitle("Näkymän nimi")
    Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Closing the menu stores the name, in whatever way it is closed.
        Field(
            menu.name ?: "", { menu.name = it.take(40) }, "Näkymän nimi", Modifier.focusRequester(requester).writing(ui),
            keyboard = KeyboardOptions(imeAction = ImeAction.Done), actions = KeyboardActions(onAny = { ui.menu = null }),
        )
        Btn("Tallenna", kind = ButtonKind.MAIN) { ui.menu = null }
    }
}

// ---------------------------------------------------------------------- the day and the time

/** The day, the time and the repeating of a task. Each press takes effect at once. */
@Composable
private fun Schedule(ui: TasksUi, task: Task, menu: TaskMenu.Schedule, wide: Boolean) {
    if (!wide) {
        ScheduleDay(ui, task)
        ScheduleTime(ui, task, menu)
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.width(312.dp)) { ScheduleDay(ui, task) }
        Column(Modifier.width(312.dp)) { ScheduleTime(ui, task, menu) }
    }
}

private val scheduleRow = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)
private val scheduleGap = Arrangement.spacedBy(6.dp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleDay(ui: TasksUi, task: Task) {
    MenuTitle("Päivä")
    MonthPicker(task.due, ui.today) { ui.setDue(task, it) }
    FlowRow(scheduleRow, horizontalArrangement = scheduleGap, verticalArrangement = scheduleGap) {
        val tomorrow = ui.today.plusDays(1)
        val next = TaskDates.nextMonday(ui.today)
        Choice("Tänään", task.due == ui.today) { ui.setDue(task, ui.today) }
        Choice("Huomenna", task.due == tomorrow) { ui.setDue(task, tomorrow) }
        Choice("Ensi viikko", task.due == next && next != tomorrow) { ui.setDue(task, next) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleTime(ui: TasksUi, task: Task, menu: TaskMenu.Schedule) {
    // One of the buttons takes the place of what was written.
    fun choose(time: LocalTime?) {
        menu.time = null
        ui.setTime(task, time)
    }
    MenuTitle("Muistutus kellonaikana")
    FlowRow(scheduleRow, horizontalArrangement = scheduleGap, verticalArrangement = scheduleGap) {
        TimeField(ui, task, menu)
        for (hour in listOf(9, 12, 16)) Choice("$hour.00", task.time == LocalTime.of(hour, 0)) { choose(LocalTime.of(hour, 0)) }
        Choice("Tunnin päästä", chosen = false) {
            menu.time = null
            ui.inAnHour(task)
        }
        if (task.time != null) Choice("Ei kellonaikaa", chosen = false) { choose(null) }
    }
    MenuTitle("Toisto")
    FlowRow(scheduleRow, horizontalArrangement = scheduleGap, verticalArrangement = scheduleGap) {
        Choice("Ei toistoa", task.repeat == null) { ui.setRepeat(task, null) }
        for (repeat in Repeat.entries) Choice(repeat.label, task.repeat == repeat) { ui.setRepeat(task, repeat) }
    }
    Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        if (task.due != null) Btn("Tyhjennä") {
            ui.cancelMenu()
            ui.setDue(task, null)
        }
        Btn("Valmis", kind = ButtonKind.MAIN) { ui.menu = null }
    }
}

private val wholeTime = Regex("""\d{1,2}[.:]\d{2}|\d{4}""")

/** A time written by hand. A whole one takes effect at once, and one like "9" when the menu is closed. */
@Composable
private fun TimeField(ui: TasksUi, task: Task, menu: TaskMenu.Schedule) {
    Field(
        menu.time ?: task.time?.let { TaskDates.show(it) } ?: "",
        { new ->
            val text = new.filter { it.isDigit() || it == '.' || it == ':' }.take(5)
            menu.time = text
            if (wholeTime.matches(text)) TaskDates.clock(text)?.let { if (it != task.time) ui.setTime(task, it) }
        },
        "14.30", Modifier.width(96.dp).writing(ui).height(46.dp),
        keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        actions = KeyboardActions(onAny = { ui.menu = null }),
    )
    // Tells how a short one is understood.
    val written = menu.time?.let { TaskDates.clock(it) }
    if (written != null && written != task.time) Choice("Klo ${TaskDates.show(written)}", chosen = false) { menu.time?.let { ui.setTime(task, written) } }
}

@Composable
private fun MonthPicker(chosen: LocalDate?, today: LocalDate, onChoose: (LocalDate) -> Unit) {
    val colors = Look.colors
    var month by remember { mutableStateOf((chosen ?: today).withDayOfMonth(1)) }
    LaunchedEffect(chosen) { if (chosen != null) month = chosen.withDayOfMonth(1) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("${TaskCalendar.months[month.monthValue - 1]} ${month.year}", Modifier.weight(1f).padding(start = 6.dp), Look.type.strong)
            IconBtn(Icons.Previous, "Edellinen kuukausi") { month = month.minusMonths(1) }
            IconBtn(Icons.Forward, "Seuraava kuukausi") { month = month.plusMonths(1) }
        }
        val first = TaskCalendar.monday(month)
        Row {
            for (n in 0L until 7) Box(Modifier.weight(1f).height(22.dp), contentAlignment = Alignment.Center) { Txt(TaskDates.shortName(first.plusDays(n)), style = Look.type.tiny, color = colors.muted) }
        }
        // Always six weeks, so that the buttons below stay where they are when the month changes.
        for (week in 0L until 6) {
            Row {
                for (n in 0L until 7) {
                    val day = first.plusDays(week * 7 + n)
                    val on = day == chosen
                    Box(
                        Modifier.weight(1f).height(36.dp).padding(1.dp).clip(RoundedCornerShape(10.dp)).background(if (on) colors.computer else Color.Transparent)
                            .border(1.dp, if (day == today && !on) colors.phone else Color.Transparent, RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { onChoose(day) }.semantics {
                                contentDescription = "${day.dayOfMonth}.${day.monthValue}.${day.year}"
                                selected = on
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Txt("${day.dayOfMonth}", style = Look.type.small, color = if (on) colors.onAccent else if (day.monthValue == month.monthValue) colors.text else colors.muted.copy(alpha = 0.6f))
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------- help

@Composable
private fun Help(ui: TasksUi, actions: AppActions, wide: Boolean) {
    Txt("Näin käytät tehtäviä", style = Look.type.section)
    if (wide) {
        for ((keys, what) in listOf(
            "Ctrl + N" to "Uusi tehtävä valittuun listaan",
            "Ctrl + L" to "Uusi lista",
            "Ctrl + 1–9" to "Siirry listaan 1–9",
            "Enter" to "Tallenna tehtävä (Shift + Enter: uusi rivi)",
            "Ctrl + F" to "Hae tehtävistä",
            "Ctrl + K" to "Kalenteri ja takaisin listoihin",
            "Ctrl + Z" to "Kumoa edellinen muutos",
            "Ctrl + Enter" to "Merkitse valittu tehtävä valmiiksi",
            "Del" to "Poista valittu tehtävä",
            "Alt + nuolet" to "Siirrä tehtävää tai vaihda sen listaa",
            "Ctrl + PgUp, PgDn" to "Vaihda näkymää",
            "Välilyönti" to "Pienennä ikkuna, kun et kirjoita",
            (actions.hotkeys()?.label(quick = true) ?: "") to "Pikaikkuna missä tahansa ohjelmassa",
            (actions.hotkeys()?.label(quick = false) ?: "") to "MyFolder esiin ja pois missä tahansa ohjelmassa",
        )) {
            if (keys.isEmpty()) continue
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Txt(keys, Modifier.width(140.dp), Look.type.small.copy(fontWeight = Look.type.strong.fontWeight))
                Txt(what, Modifier.weight(1f), Look.type.small)
            }
        }
    } else {
        Txt("Napauta tehtävää muokataksesi sitä. Pidä sormea tehtävän päällä hetki, niin voit vetää sen toiseen paikkaan; näytön reunassa lista vaihtuu viereiseen.", style = Look.type.small)
    }
    Txt("Päivä kirjoittamalla", style = Look.type.strong)
    Txt(
        "Kirjoita tehtävän perään @huomenna, @pe, @12.10. tai @+3 (kolmen päivän päästä). Kellonaika: @pe 14:00 tai @14:30, ja laite muistuttaa silloin. " +
            "Toisto: @joka ma, @arkisin, @päivittäin tai @kuukausittain.",
        style = Look.type.small,
    )
    Btn("Selvä", kind = ButtonKind.MAIN) { ui.menu = null }
}
