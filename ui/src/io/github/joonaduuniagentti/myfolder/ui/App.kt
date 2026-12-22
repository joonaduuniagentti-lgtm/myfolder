package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val BAR_HEIGHT = 72.dp

private val Tab.icon: ImageVector
    get() = when (this) {
        Tab.HOME -> Icons.Home
        Tab.TASKS -> Icons.Done
        Tab.NOTES -> Icons.Notes
        Tab.TRANSFER -> Icons.Transfer
        Tab.SETTINGS -> Icons.Settings
    }

/**
 * The whole app, the same on the phone and on the computer. On a wide window the places are
 * in a column at the side, on a narrow one in a bar at the bottom. Starting a new note is one
 * press away wherever the user is.
 */
@Composable
fun MyFolderApp(state: AppState?, actions: AppActions, nav: Navigator, theme: ThemeChoice, faces: Typefaces, visible: Boolean = true) {
    MyFolderTheme(theme, faces) {
        BoxWithConstraints(
            Modifier.fillMaxSize().background(Look.colors.background).windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                .onPreviewKeyEvent { nav.onKey(it) },
        ) {
            val wide = maxWidth >= 760.dp
            val sideBySide = maxWidth >= 940.dp // room for the list of notes and the note at once
            if (state == null) {
                Page("MyFolder", wide) { Hint("Luetaan tilaa…") }
                return@BoxWithConstraints
            }
            // Without its permissions the app can do nothing yet, so there is nowhere else to go.
            val ready = state.permissions?.enough != false
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    if (ready) SideBar(state, nav)
                    Box(Modifier.weight(1f).fillMaxHeight()) { Place(state, actions, nav, theme, wide = nav.tab != Tab.NOTES || sideBySide, visible) }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    // While a note is written on a narrow screen, all the room is for the note.
                    val bar = ready && !(nav.tab == Tab.NOTES && nav.note != null)
                    // The keyboard covers the bar first, and only the rest of it takes room from the screen.
                    Box(Modifier.weight(1f).fillMaxWidth().consumeWindowInsets(PaddingValues(bottom = if (bar) BAR_HEIGHT else 0.dp))) {
                        Place(state, actions, nav, theme, wide = false, visible)
                    }
                    if (bar) BottomBar(state, nav)
                }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).padding(bottom = if (wide) 24.dp else 92.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (open in nav.unstored) Unstored(open, nav)
                UndoDelete(actions, nav)
                nav.tasks?.let { TaskToast(it) }
            }
        }
    }
}

@Composable
private fun Place(state: AppState, actions: AppActions, nav: Navigator, theme: ThemeChoice, wide: Boolean, visible: Boolean) {
    if (state.permissions?.enough == false) {
        HomeScreen(state, actions, nav, wide)
        return
    }
    if (nav.showTrash) {
        TrashScreen(actions, state.onPhone, wide) { nav.showTrash = false }
        return
    }
    if (nav.showConflicts) {
        ConflictsScreen(actions, wide, visible) { nav.showConflicts = false }
        return
    }
    if (nav.showTaskSettings) {
        TaskSettingsScreen(state, actions, nav, wide)
        return
    }
    // "Back" returns to the first place before it leaves the app.
    actions.OnBack(nav.tab != Tab.HOME && nav.note == null) { if (nav.showDeletedNotes) nav.showDeletedNotes = false else nav.show(Tab.HOME) }
    when (nav.tab) {
        Tab.HOME -> HomeScreen(state, actions, nav, wide)
        Tab.TASKS -> TasksScreen(state, actions, nav, wide, visible)
        Tab.NOTES -> NotesScreen(state, actions, nav, wide, visible)
        Tab.TRANSFER -> TransferScreen(state, actions, wide)
        Tab.SETTINGS -> SettingsScreen(state, actions, nav, theme, wide)
    }
}

/**
 * The keyboard shortcuts. True if [event] was one of them. On the computer the window asks this
 * first, so they work also when nothing has the keyboard.
 */
fun Navigator.onKey(event: KeyEvent): Boolean {
    val ui = tasks
    if (tab == Tab.TASKS && !showTaskSettings && ui != null && tasksKey(ui, this, event)) return true
    if (event.type == KeyEventType.KeyDown && event.isCtrlPressed && !event.isAltPressed && event.key == Key.N) {
        if (tab == Tab.TASKS) newTask() else newNote()
        return true
    }
    return false
}

/** True when a bare space means "out of my way": in the tasks, when nothing is being written or chosen. */
fun Navigator.spaceMinimizes(): Boolean {
    val ui = tasks ?: return false
    return tab == Tab.TASKS && !showTaskSettings && ui.menu == null && ui.writingIn == null && ui.store.prefs[TaskPrefs.SPACE_MINIMIZES] != "0"
}

/** How many things wait for the user behind a tab. */
private fun waiting(state: AppState, tab: Tab): Int = when (tab) {
    Tab.HOME -> state.waiting
    Tab.TRANSFER -> state.sends.outgoing.size
    else -> 0
}

@Composable
private fun SideBar(state: AppState, nav: Navigator) {
    val colors = Look.colors
    Row(Modifier.width(240.dp).fillMaxHeight()) {
        Column(Modifier.weight(1f).fillMaxHeight().background(colors.panel).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Txt("MyFolder", Modifier.padding(start = 6.dp, top = 10.dp, bottom = 16.dp), Look.type.headline)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.between)
                    .clickable(role = Role.Button) { nav.newNote() }.padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Glyph(Icons.Plus, colors.onAccent, 18.dp)
                Txt("Uusi muistiinpano", style = Look.type.strong, color = colors.onAccent, maxLines = 1)
            }
            Gap(10.dp)
            for (tab in Tab.entries) {
                val here = nav.tab == tab
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (here) colors.raised else colors.panel)
                        .clickable(role = Role.Tab) { nav.show(tab) }.semantics { selected = here }
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box {
                        Glyph(tab.icon, if (here) colors.phone else colors.muted, 20.dp)
                        Badge(waiting(state, tab))
                    }
                    Txt(tab.label, style = if (here) Look.type.strong else Look.type.body, color = if (here) colors.text else colors.muted, maxLines = 1)
                }
            }
            Spacer(Modifier.weight(1f))
            Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val color = when {
                    state.error != null || state.linkState == LinkState.REFUSED -> colors.danger
                    state.connected -> colors.phone
                    else -> colors.muted
                }
                Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                Txt(
                    when {
                        state.connected -> "Yhteys päällä"
                        state.linkState == LinkState.NOT_PAIRED -> "Ei paritettu"
                        else -> "Ei yhteyttä"
                    },
                    style = Look.type.small, color = colors.muted, maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(1.dp).fillMaxHeight().background(colors.line))
    }
}

@Composable
private fun BottomBar(state: AppState, nav: Navigator) {
    val colors = Look.colors
    Column(Modifier.fillMaxWidth().background(colors.panel)) {
        Divider()
        Row(Modifier.fillMaxWidth().height(BAR_HEIGHT).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            BarItem(Tab.HOME, state, nav)
            BarItem(Tab.TASKS, state, nav)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(54.dp).clip(RoundedCornerShape(18.dp)).background(colors.between)
                        .clickable(role = Role.Button) { nav.newNote() }.semantics { contentDescription = "Uusi muistiinpano" },
                    contentAlignment = Alignment.Center,
                ) { Glyph(Icons.Plus, colors.onAccent, 26.dp) }
            }
            BarItem(Tab.NOTES, state, nav)
            BarItem(Tab.TRANSFER, state, nav)
        }
    }
}

@Composable
private fun RowScope.BarItem(tab: Tab, state: AppState, nav: Navigator) {
    val here = nav.tab == tab
    val color = if (here) Look.colors.phone else Look.colors.muted
    Column(
        // The longest name gets the most room.
        Modifier.weight(if (tab == Tab.NOTES) 1.4f else 1f).fillMaxHeight().clip(RoundedCornerShape(14.dp)).clickable(role = Role.Tab) { nav.show(tab) }.semantics { selected = here },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
    ) {
        Box {
            Glyph(tab.icon, color, 22.dp)
            Badge(waiting(state, tab))
        }
        Txt(tab.label, style = Look.type.tiny, color = color, maxLines = 1)
    }
}

/** The strip at the bottom that tells of something and offers one thing to do about it. */
@Composable
private fun Strip(text: String, color: Color, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.padding(horizontal = 16.dp).widthIn(max = 460.dp).clip(shape).background(Look.colors.raised).border(1.dp, color, shape)
            .heightIn(min = 52.dp).padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Txt(text, Modifier.weight(1f, fill = false).padding(vertical = 8.dp), Look.type.small, maxLines = 3)
        content()
    }
}

/** Tells what was done to the tasks, and takes it back with one press. */
@Composable
private fun TaskToast(ui: TasksUi) {
    val toast = ui.toast ?: return
    LaunchedEffect(toast) {
        delay(5_000)
        if (ui.toast === toast) ui.toast = null
    }
    Strip(toast.text, Look.colors.line) {
        if (toast.undo) Btn("Kumoa", kind = ButtonKind.MAIN) { ui.undo() } else GapWide(10.dp)
    }
}

/** A closed note whose last changes could not be stored. They are kept, and storing them is tried again and again. */
@Composable
private fun Unstored(open: OpenNote, nav: Navigator) {
    Strip("Ei tallennettu vielä: ${open.name}. ${open.problem}", Look.colors.danger) { Btn("Avaa") { nav.openUnstored(open) } }
}

/** A deleted note can be taken back with one press for a while. */
@Composable
private fun UndoDelete(actions: AppActions, nav: Navigator) {
    val deleted = nav.justDeleted ?: return
    val scope = rememberCoroutineScope()
    LaunchedEffect(deleted) {
        delay(7_000)
        if (nav.justDeleted == deleted) nav.justDeleted = null
    }
    Strip("Poistettu: ${deleted.second}", Look.colors.line) {
        Btn("Kumoa poisto", kind = ButtonKind.MAIN) {
            nav.justDeleted = null
            scope.launch {
                withContext(Dispatchers.IO) {
                    try {
                        actions.notes()?.restore(deleted.first)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }
}
