package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskList
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskPrefs
import io.github.joonaduuniagentti.myfolder.core.tasks.TasksStore
import kotlinx.coroutines.delay

/** What is being written in the quick window. Kept while the window is closed, so a half-written task is there the next time. */
class QuickState {
    internal var text by mutableStateOf(TextFieldValue())
    internal var tags by mutableStateOf<List<String>>(emptyList())
    internal var told by mutableStateOf<String?>(null)
    internal var writesNote by mutableStateOf(false)

    /** True if a note was the last thing written, and not a task. */
    val wroteNote: Boolean get() = writesNote
    internal val notes = Navigator(Tab.NOTES)

    /** Called each time the window is opened: it begins with what the user has chosen for it. */
    fun open(store: TasksStore?) {
        told = null
        writesNote = store?.prefs?.get(TaskPrefs.QUICK_NOTE) == TaskPrefs.YES
        if (writesNote) notes.newNote()
    }

    /** The window goes away; a note is stored. */
    fun close() {
        notes.closeNote()
    }

    fun storeAndWait() = notes.storeAndWait()
}

/** The small window that opens over every other program: a task or a note is written, and the window goes away. */
@Composable
fun QuickPanel(
    quick: QuickState,
    actions: AppActions,
    theme: ThemeChoice,
    faces: Typefaces,
    onClose: () -> Unit,
    onOpenMain: () -> Unit,
    /** Wraps the part of the window by which it can be moved. */
    movable: @Composable (@Composable () -> Unit) -> Unit = { it() },
) {
    MyFolderTheme(theme, faces) {
        val colors = Look.colors
        Column(
            Modifier.fillMaxSize().background(colors.background).border(1.dp, colors.computer).onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) {
                    onClose()
                    true
                } else {
                    false
                }
            }.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            movable {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Segments(listOf("Tehtävä", "Muistiinpano"), if (quick.writesNote) 1 else 0) {
                        quick.writesNote = it == 1
                        if (quick.writesNote) quick.notes.newNote() else quick.notes.closeNote()
                    }
                    Spacer(Modifier.weight(1f))
                    TextBtn("Avaa MyFolder", onOpenMain)
                    IconBtn(Icons.Close, "Sulje", onClick = onClose)
                }
            }
            val store = actions.tasks()
            if (quick.writesNote) {
                QuickNote(actions, quick.notes, onClose)
            } else if (store != null) {
                QuickTask(quick, store)
            } else {
                Hint("MyFolder käynnistyy…")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickTask(quick: QuickState, store: TasksStore) {
    val colors = Look.colors
    var board by remember(store) { mutableStateOf(store.board) }
    DisposableEffect(store) {
        val watcher = { board = store.board }
        store.watch(watcher)
        onDispose { store.unwatch(watcher) }
    }
    var listId by remember { mutableStateOf(store.prefs[TaskPrefs.QUICK_LIST] ?: store.prefs[TaskPrefs.LIST]) }
    val chosen = board.list(listId) ?: board.lists.firstOrNull()
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        repeat(3) { withFrameNanos { } }
        requester.requestFocus()
    }
    LaunchedEffect(quick.told) {
        if (quick.told == null) return@LaunchedEffect
        delay(2_500)
        quick.told = null
    }

    // Every list one press away: the view that was open last comes first.
    val views = board.views.sortedByDescending { it.id == store.prefs[TaskPrefs.VIEW] }

    fun step(by: Int) {
        val all = views.flatMap { board.listsOf(it.id) }
        if (all.isNotEmpty()) listId = all[(all.indexOfFirst { it.id == chosen?.id } + by + all.size) % all.size].id
    }

    fun add() {
        val task = store.addTask(chosen?.id, quick.text.text, quick.tags) ?: return
        val list = board.list(task.listId) ?: store.board.list(task.listId)
        store.prefs[TaskPrefs.QUICK_LIST] = task.listId
        listId = task.listId
        quick.text = TextFieldValue()
        quick.tags = emptyList()
        quick.told = "Lisätty listaan ${list?.name?.ifBlank { "Nimetön" } ?: "Tehtävät"}"
        requester.requestFocus()
    }

    val shape = RoundedCornerShape(12.dp)
    BasicTextField(
        quick.text, { quick.text = it },
        Modifier.fillMaxWidth().focusRequester(requester).onPreviewKeyEvent {
            when {
                it.type != KeyEventType.KeyDown -> false
                it.key == Key.Enter || it.key == Key.NumPadEnter -> {
                    if (it.isShiftPressed) quick.text = withLineBreak(quick.text) else add()
                    true
                }
                // The list is chosen without leaving the text.
                it.key == Key.Tab -> {
                    step(if (it.isShiftPressed) -1 else 1)
                    true
                }
                else -> false
            }
        }.semantics { contentDescription = "Uusi tehtävä" },
        textStyle = Look.type.body.copy(color = colors.text), cursorBrush = SolidColor(colors.phone), minLines = 2, maxLines = 5,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    ) { inner ->
        Box(Modifier.clip(shape).background(colors.panel).border(1.dp, colors.line, shape).padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (quick.text.text.isEmpty()) Txt("Uusi tehtävä, esim. Soita Matille @pe 14:00", color = colors.muted, maxLines = 1)
            inner()
        }
    }
    if (board.tags.isNotEmpty()) TagPicker(board.tags, quick.tags) { quick.tags = it }
    val several = views.count { board.listsOf(it.id).isNotEmpty() } > 1
    Column(Modifier.fillMaxWidth().heightIn(max = 150.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (view in views) {
            val lists = board.listsOf(view.id)
            if (lists.isEmpty()) continue
            if (several) Txt(view.name, style = Look.type.tiny, color = colors.muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (list in lists) key(list.id) { ListChip(list, list.id == chosen?.id) { listId = list.id } }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val told = quick.told
        Txt(told ?: "Enter lisää, sarkain vaihtaa listaa, Esc sulkee", Modifier.weight(1f), Look.type.small, if (told != null) colors.phone else colors.muted, maxLines = 1)
        Btn("Lisää", kind = ButtonKind.MAIN, enabled = quick.text.text.isNotBlank()) { add() }
    }
}

@Composable
private fun ListChip(list: TaskList, on: Boolean, onClick: () -> Unit) {
    val colors = Look.colors
    val color = tone(list.color)
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.clip(shape).background(if (on) colors.raised else colors.panel).border(1.dp, if (on) color else colors.line, shape).quietClick(onClick = onClick)
            .semantics { selected = on }.heightIn(min = 34.dp).padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(color))
        Txt(list.name.ifBlank { "Nimetön" }, style = Look.type.small, color = if (on) colors.text else colors.muted, maxLines = 1)
    }
}
