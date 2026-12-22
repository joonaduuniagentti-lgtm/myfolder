package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.joonaduuniagentti.myfolder.core.notes.ListKind
import io.github.joonaduuniagentti.myfolder.core.notes.ListMarker
import io.github.joonaduuniagentti.myfolder.core.notes.NoteEvent
import io.github.joonaduuniagentti.myfolder.core.notes.NoteInfo
import io.github.joonaduuniagentti.myfolder.core.notes.NotesStore
import io.github.joonaduuniagentti.myfolder.core.notes.RichText
import io.github.joonaduuniagentti.myfolder.core.sync.Texts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Opens the note that was asked for, and keeps the open note and the stored one the same. */
@Composable
private fun KeepNote(store: NotesStore?, nav: Navigator, visible: Boolean) {
    // Opens what was asked for as soon as the notes are there.
    val wanted = nav.wanted
    LaunchedEffect(wanted, store) {
        if (wanted == null || store == null) return@LaunchedEffect
        val opened = withContext(Dispatchers.IO) {
            try {
                (if (wanted.id == null) store.newNote() else store.open(wanted.id))?.let { OpenNote(it) }
            } catch (_: Exception) {
                null
            }
        }
        nav.opened(opened)
    }

    val note = nav.note
    if (note != null) {
        LaunchedEffect(note, visible) {
            while (visible) {
                note.round { work -> withContext(Dispatchers.IO) { work() } }
                if (note.isGone) {
                    nav.closeNote()
                    break
                }
                delay(200)
            }
        }
    }
}

/** A note in the quick window of the computer: only the editor. [onClosed] is called when the note has been closed or deleted. */
@Composable
internal fun QuickNote(actions: AppActions, nav: Navigator, onClosed: () -> Unit) {
    KeepNote(actions.notes(), nav, visible = true)
    val note = nav.note
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(note) { if (note != null) opened = true else if (opened) onClosed() }
    if (note != null) key(note) { NoteEditorView(note, actions, nav, wide = false) }
}

/** The notes: the list and the editor side by side where there is room, one at a time where there is not. */
@Composable
internal fun NotesScreen(state: AppState, actions: AppActions, nav: Navigator, wide: Boolean, visible: Boolean) {
    val store = actions.notes()
    KeepNote(store, nav, visible)
    val note = nav.note

    if (wide) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(310.dp).fillMaxHeight()) { NoteList(store, state, nav, visible, compact = true) }
            Spacer(Modifier.width(1.dp).fillMaxHeight().background(Look.colors.line))
            Box(Modifier.weight(1f).fillMaxHeight()) {
                if (note != null) {
                    key(note) { NoteEditorView(note, actions, nav, wide = true) }
                } else {
                    Column(
                        Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Txt("Valitse muistiinpano tai aloita uusi.", color = Look.colors.muted)
                        Btn("Uusi muistiinpano", kind = ButtonKind.MAIN, icon = Icons.Plus) { nav.newNote() }
                    }
                }
            }
        }
    } else if (note != null) {
        actions.OnBack(true) { nav.closeNote() }
        key(note) { NoteEditorView(note, actions, nav, wide = false) }
    } else {
        NoteList(store, state, nav, visible, compact = false)
    }
}

// ---------------------------------------------------------------------- the list

@Composable
private fun NoteList(store: NotesStore?, state: AppState, nav: Navigator, visible: Boolean, compact: Boolean) {
    var notes by remember { mutableStateOf<List<NoteInfo>?>(null) }
    var deleted by remember { mutableStateOf<List<NoteInfo>>(emptyList()) }
    var usable by remember { mutableStateOf(true) }
    var round by remember { mutableStateOf(0) }
    val search = nav.search
    LaunchedEffect(store, search, visible, round) {
        while (visible && store != null) {
            try {
                withContext(Dispatchers.IO) { Triple(store.list(search), store.deleted(), store.isUsable()) }.let {
                    notes = it.first
                    deleted = it.second
                    usable = it.third
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            delay(700)
        }
    }
    val scope = rememberCoroutineScope()

    fun act(work: (NotesStore) -> Unit) {
        val target = store ?: return
        scope.launch {
            withContext(Dispatchers.IO) {
                try {
                    work(target)
                } catch (_: Exception) {
                }
            }
            round++
        }
    }

    val side = if (compact) 14.dp else 20.dp
    val list = notes
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(start = side, end = side, top = if (compact) 18.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (nav.showDeletedNotes) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(Icons.Back, "Takaisin muistiinpanoihin") { nav.showDeletedNotes = false }
                    Txt("Poistetut", style = if (compact) Look.type.headline else Look.type.title)
                }
            } else {
                if (!compact) Txt("Muistiinpanot", style = Look.type.title)
                Field(nav.search, { nav.search = it }, "Hae muistiinpanoista", icon = Icons.Search, clearable = true)
            }
        }
        val padding = PaddingValues(start = side, end = side, top = 12.dp, bottom = 28.dp)
        if (nav.showDeletedNotes) {
            DeletedNotes(deleted, padding, onRestore = { id -> act { it.restore(id) } }, onErase = { ids -> act { store -> ids.forEach(store::erase) } })
        } else if (store == null || list == null) {
            Hint(if (state.error != null) "Muistiinpanoja ei voi lukea: ${state.error}" else "Luetaan…", Modifier.padding(side))
        } else if (!usable) {
            Hint("Muistiinpanot ovat jakokansiossa, ja kansiota ei löydy. Katso kohta Tila.", Modifier.padding(side), Look.colors.danger)
        } else {
            LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (list.isEmpty()) {
                    item(key = "empty") {
                        Hint(
                            if (search.isNotBlank()) "Mikään muistiinpano ei sisällä hakusanoja. Lukittujen tekstiä ei haeta."
                            else "Ei vielä muistiinpanoja. Aloita plus-painikkeesta: teksti tallentuu itsestään ja siirtyy toiseen laitteeseen, kun yhteys on päällä.",
                        )
                    }
                }
                items(list, key = { it.id }) { info ->
                    NoteRow(
                        info, chosen = nav.note?.id == info.id,
                        onOpen = { nav.openNote(info.id) },
                        onDelete = {
                            notes = list.filter { it.id != info.id }
                            if (nav.note?.id == info.id) nav.deleteOpenNote(store) else act { nav.delete(it, info.id, info.title) }
                        },
                        onKeep = { act { it.keepVersion(info.id) } },
                    )
                }
                if (deleted.isNotEmpty() && search.isBlank()) {
                    item(key = "deleted") {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { nav.showDeletedNotes = true }.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Glyph(Icons.Trash, Look.colors.muted, 18.dp)
                            Txt("Poistetut (${deleted.size})", Modifier.weight(1f), Look.type.small, Look.colors.muted)
                            Glyph(Icons.Forward, Look.colors.muted, 16.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NoteRow(info: NoteInfo, chosen: Boolean, onOpen: () -> Unit, onDelete: () -> Unit, onKeep: () -> Unit) {
    val colors = Look.colors
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(if (chosen) colors.raised else colors.panel)
            .border(1.dp, if (chosen) colors.computer else colors.line, shape)
            .clickable(onClick = onOpen).padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
    ) {
        Row {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (info.pinned) Glyph(Icons.Pin, colors.phone, 14.dp)
                    if (info.locked) Glyph(Icons.Lock, colors.phone, 14.dp)
                    Txt(info.title, style = Look.type.strong, maxLines = 1)
                }
                if (info.preview.isNotBlank()) Txt(info.preview, style = Look.type.small, color = colors.muted, maxLines = 2)
                val facts = ArrayList<String>()
                facts += Texts.dayAndClock(info.modified, System.currentTimeMillis())
                if (info.tasks > 0) facts += "${info.tasksDone}/${info.tasks} tehty"
                Txt(facts.joinToString(", "), style = Look.type.tiny.copy(fontWeight = FontWeight.Normal), color = colors.muted, maxLines = 1)
            }
            IconBtn(Icons.Trash, "Poista muistiinpano ${info.title}", size = 19.dp, onClick = onDelete)
        }
        if (info.versionOf != null) {
            Column(Modifier.padding(top = 8.dp, end = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Hint("Muistiinpanoa muokattiin molemmissa laitteissa yhtä aikaa. Tämä on toinen versio.", color = colors.warning)
                Btn("Pidä omana muistiinpanona", onClick = onKeep)
            }
        }
    }
}

@Composable
private fun DeletedNotes(notes: List<NoteInfo>, padding: PaddingValues, onRestore: (String) -> Unit, onErase: (List<String>) -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf<String?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "about") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Hint(
                    if (notes.isEmpty()) "Ei poistettuja muistiinpanoja."
                    else "Poistetut muistiinpanot säilyvät ${NotesStore.KEEP_DELETED_DAYS} päivää ja häviävät sitten pysyvästi molemmista laitteista.",
                )
                if (notes.isNotEmpty()) {
                    if (confirm) {
                        Txt("Poistetaanko kaikki pysyvästi? Tätä ei voi perua.")
                        Buttons {
                            Btn("Poista kaikki pysyvästi", kind = ButtonKind.DANGER) {
                                confirm = false
                                onErase(notes.map { it.id })
                            }
                            Btn("Peruuta") { confirm = false }
                        }
                    } else {
                        Btn("Tyhjennä poistetut", icon = Icons.Trash) { confirm = true }
                    }
                }
            }
        }
        items(notes, key = { it.id }) { info ->
            Panel {
                Txt(info.title, style = Look.type.strong, maxLines = 1)
                if (info.preview.isNotBlank()) Txt(info.preview, style = Look.type.small, color = Look.colors.muted, maxLines = 2)
                if (asked == info.id) {
                    Txt("Poistetaanko tämä pysyvästi molemmista laitteista? Tätä ei voi perua.")
                    Buttons {
                        Btn("Poista", kind = ButtonKind.DANGER) {
                            asked = null
                            onErase(listOf(info.id))
                        }
                        Btn("Peruuta") { asked = null }
                    }
                } else {
                    Buttons {
                        Btn("Palauta", icon = Icons.Restore) { onRestore(info.id) }
                        Btn("Poista pysyvästi") { asked = info.id }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------- the editor

@Composable
private fun NoteEditorView(note: OpenNote, actions: AppActions, nav: Navigator, wide: Boolean) {
    val scope = rememberCoroutineScope()
    var askPassword by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf<String?>(null) }

    fun act(doing: String? = null, work: () -> Unit) {
        scope.launch {
            working = doing
            failure = withContext(Dispatchers.IO) {
                try {
                    work()
                    null
                } catch (e: Exception) {
                    Texts.noteProblem(e)
                }
            }
            working = null
            note.refresh()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = if (wide) 16.dp else 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!wide) IconBtn(Icons.Back, "Takaisin", color = Look.colors.text) { nav.closeNote() }
                Txt(
                    working ?: when (note.savedState) {
                        OpenNote.Saved.NOTHING -> if (note.isFresh) "Uusi muistiinpano" else ""
                        OpenNote.Saved.WRITING -> "Tallennetaan…"
                        OpenNote.Saved.STORED -> "Tallennettu"
                        OpenNote.Saved.FAILED -> "Ei tallennu, yritetään uudelleen"
                    },
                    Modifier.weight(1f).padding(start = 6.dp), Look.type.small,
                    if (note.savedState == OpenNote.Saved.FAILED) Look.colors.danger else Look.colors.muted, maxLines = 1,
                )
                if (!note.needsPassword) {
                    val stored = note.id != null || !note.isFresh
                    IconBtn(
                        Icons.Pin, if (note.isPinned) "Poista kiinnitys" else "Kiinnitä listan alkuun",
                        color = if (note.isPinned) Look.colors.phone else Look.colors.muted, enabled = stored,
                    ) {
                        val content = note.contentNow()
                        val pin = !note.isPinned
                        act { note.setPinned(pin, content) }
                    }
                    IconBtn(
                        if (note.isLocked) Icons.Lock else Icons.Unlock, if (note.isLocked) "Salasana on käytössä" else "Suojaa salasanalla",
                        color = if (note.isLocked) Look.colors.phone else Look.colors.muted, enabled = stored,
                    ) { askPassword = true }
                }
                IconBtn(Icons.Trash, "Poista tämä muistiinpano", enabled = note.id != null || !note.isFresh) { actions.notes()?.let { nav.deleteOpenNote(it) } }
                if (wide) IconBtn(Icons.Close, "Sulje muistiinpano") { nav.closeNote() }
            }
            if (note.savedState == OpenNote.Saved.FAILED) Hint(note.problem, Modifier.padding(horizontal = 22.dp), Look.colors.danger)
            else failure?.let { Hint(it, Modifier.padding(horizontal = 22.dp), Look.colors.danger) }
            note.event?.let { event ->
                Row(Modifier.padding(start = 22.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Hint(told(event), Modifier.weight(1f), Look.colors.warning)
                    TextBtn("Selvä") { note.eventSeen() }
                }
            }
            if (note.isDeleted) {
                Hint(
                    "Tämä muistiinpano poistettiin toisella laitteella. Se palaa, jos kirjoitat siihen jotain.",
                    Modifier.padding(horizontal = 22.dp, vertical = 6.dp), Look.colors.warning,
                )
            }
            if (note.needsPassword) {
                UnlockView(note)
            } else {
                NoteText(note, Modifier.weight(1f), wide)
                Toolbar(note)
            }
        }
        if (askPassword) {
            actions.OnBack(true) { askPassword = false }
            PasswordQuestion(
                note.isLocked,
                onClose = { askPassword = false },
                onSet = { password ->
                    askPassword = false
                    val content = note.contentNow()
                    act("Lukitaan…") { note.lock(password, content) }
                },
                onRemove = {
                    askPassword = false
                    val content = note.contentNow()
                    act { note.removeLock(content) }
                },
            )
        }
    }
}

private fun told(event: NoteEvent): String = when (event) {
    NoteEvent.OTHER_VERSION ->
        "Muistiinpanoa oli muokattu molemmissa laitteissa. Tässä on toisen laitteen uudempi versio. Oma versiosi on listassa merkinnällä toinen versio."
    NoteEvent.LOCKED_ELSEWHERE ->
        "Muistiinpano lukittiin toisella laitteella. Kirjoittamasi jäi tähän omaksi muistiinpanokseen ilman salasanaa."
    NoteEvent.PASSWORD_CHANGED_ELSEWHERE ->
        "Salasana vaihdettiin toisella laitteella. Kirjoittamasi jäi tähän omaksi muistiinpanokseen, jossa on vanha salasana."
    NoteEvent.ERASED_ELSEWHERE ->
        "Muistiinpano poistettiin pysyvästi toisella laitteella. Kirjoittamasi jäi tähän omaksi muistiinpanokseen."
}

/** The title line and the text. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteText(note: OpenNote, modifier: Modifier, wide: Boolean) {
    val colors = Look.colors
    val focus = remember { FocusRequester() }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    // A new note is ready for writing at once: the cursor is in the text and the keyboard is open.
    LaunchedEffect(note) {
        if (note.startedNew) {
            try {
                focus.requestFocus()
            } catch (_: IllegalStateException) {
            }
        }
    }
    val titleField = remember(note) { FieldText() }
    val bodyField = remember(note) { FieldText() }
    val doc = remember(note.revision, note.body.text) { note.editor.doc }
    val look = remember(doc, colors) { NoteLook(doc, colors) }
    val side = if (wide) 28.dp else 20.dp

    BoxWithConstraints(modifier.fillMaxWidth()) {
        // The text takes all the room there is, so that a press anywhere below it goes on writing.
        val room = (maxHeight - 120.dp).coerceAtLeast(160.dp)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = side)) {
            Column(Modifier.widthIn(max = 760.dp)) {
                val title = note.title
                titleField.Drawn(title)
                BasicTextField(
                    title, { note.onTitle(titleField.changed(it, note.title)) },
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp).semantics { contentDescription = "Otsikko" },
                    textStyle = Look.type.noteTitle.copy(color = colors.text),
                    cursorBrush = SolidColor(colors.phone),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focus.requestFocus() }),
                ) { inner ->
                    if (note.title.text.isEmpty()) Txt("Otsikko", style = Look.type.noteTitle, color = colors.muted.copy(alpha = 0.6f))
                    inner()
                }
                val body = note.body
                bodyField.Drawn(body)
                BasicTextField(
                    body, { note.onBody(bodyField.changed(it, note.body)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = room).focusRequester(focus)
                        .semantics { contentDescription = "Muistiinpanon teksti" }
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown || !event.isCtrlPressed) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.B -> note.change { toggleStyle(RichText.BOLD) }
                                Key.I -> note.change { toggleStyle(RichText.ITALIC) }
                                Key.Z -> note.change { if (event.isShiftPressed) redo() else undo() }
                                Key.Y -> note.change { redo() }
                                else -> return@onPreviewKeyEvent false
                            }
                            true
                        }
                        // A press on a task's box ticks it, without moving the cursor or opening the keyboard.
                        .pointerInput(note) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                val task = taskAt(note.editor.doc, layout, down.position, 10.dp.toPx())
                                if (task != null) {
                                    down.consume()
                                    val up = waitForUpOrCancellation(PointerEventPass.Initial)
                                    if (up != null) {
                                        up.consume()
                                        note.change { toggleTask(task) }
                                    }
                                }
                            }
                        }
                        .drawWithContent {
                            drawContent()
                            val result = layout ?: return@drawWithContent
                            val text = result.layoutInput.text.text
                            if (text != doc.text) return@drawWithContent // the picture of the text is not this text yet
                            for (index in text.indices) {
                                val done = text[index] == ListMarker.DONE
                                if (!done && text[index] != ListMarker.TODO) continue
                                if (!isMarker(doc, index)) continue
                                val line = result.getLineForOffset(index)
                                val middle = (result.getLineTop(line) + result.getLineBottom(line)) / 2
                                val size = 17.dp.toPx()
                                val at = Offset(result.getHorizontalPosition(index, true), middle - size / 2)
                                val round = CornerRadius(5.dp.toPx())
                                if (done) {
                                    drawRoundRect(colors.phone, at, Size(size, size), round)
                                    val tick = Path().apply {
                                        moveTo(at.x + size * 0.26f, at.y + size * 0.53f)
                                        lineTo(at.x + size * 0.44f, at.y + size * 0.70f)
                                        lineTo(at.x + size * 0.75f, at.y + size * 0.33f)
                                    }
                                    drawPath(tick, colors.onAccent, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
                                } else {
                                    drawRoundRect(colors.muted, at, Size(size, size), round, style = Stroke(1.6.dp.toPx()))
                                }
                            }
                        },
                    textStyle = Look.type.note.copy(color = colors.text),
                    cursorBrush = SolidColor(colors.phone),
                    visualTransformation = look,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    onTextLayout = { layout = it },
                ) { inner ->
                    if (note.body.text.isEmpty()) Txt("Kirjoita tähän…", style = Look.type.note, color = colors.muted.copy(alpha = 0.7f))
                    inner()
                }
                Gap(40.dp)
            }
        }
    }
}

private fun isMarker(doc: RichText, index: Int): Boolean {
    var start = index
    while (start > 0 && doc.text[start - 1] == ' ') start--
    return (start == 0 || doc.text[start - 1] == '\n') && index + 1 < doc.length && doc.text[index + 1] == ' '
}

/** The task whose box is at [position], as an index into the text, or null. */
private fun taskAt(doc: RichText, layout: TextLayoutResult?, position: Offset, slack: Float): Int? {
    val result = layout ?: return null
    if (result.layoutInput.text.text != doc.text || position.y < 0 || position.y > result.size.height) return null
    val visual = result.getLineForVerticalPosition(position.y)
    val start = result.getLineStart(visual)
    if (start > 0 && doc.text[start - 1] != '\n') return null // the second row of a long line has no box
    val line = doc.lineOf(start)
    val marker = ListMarker.of(doc.lineText(line)) ?: return null
    if (marker.kind != ListKind.TODO && marker.kind != ListKind.DONE) return null
    val index = doc.lineStart(line) + marker.indent
    val left = result.getHorizontalPosition(index, true)
    val right = result.getHorizontalPosition((index + 2).coerceAtMost(doc.length), true)
    return index.takeIf { position.x >= left - slack && position.x <= right + slack / 3 }
}

/**
 * Fonts draw the letter that stands for a task's box in different widths, or not at all. So it
 * is made too small to matter, and the room for the box comes from the space after it.
 */
private val boxSpace = SpanStyle(color = Color.Transparent, fontSize = 1.sp, letterSpacing = 21.sp)

/** Shows the formatting. The letters stay the same, so the cursor needs no translating. */
private class NoteLook(private val doc: RichText, private val colors: Palette) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText =
        TransformedText(if (text.text == doc.text) styled() else text, OffsetMapping.Identity)

    private fun styled(): AnnotatedString = buildAnnotatedString {
        append(doc.text)
        doc.forEachRun { start, end, style ->
            addStyle(
                SpanStyle(
                    fontWeight = if (style and RichText.BOLD != 0) FontWeight.SemiBold else null,
                    fontStyle = if (style and RichText.ITALIC != 0) FontStyle.Italic else null,
                    textDecoration = if (style and RichText.STRIKE != 0) TextDecoration.LineThrough else null,
                ),
                start, end,
            )
        }
        var start = 0
        for (line in 0 until doc.lineCount) {
            val end = doc.text.indexOf('\n', start).let { if (it < 0) doc.length else it }
            when (doc.heading(line)) {
                1 -> addStyle(SpanStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold), start, end)
                2 -> addStyle(SpanStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold), start, end)
                else -> ListMarker.of(doc.text.substring(start, end))?.let { marker ->
                    val sign = start + marker.indent
                    when (marker.kind) {
                        // The box is drawn by the editor over the letter that stands for it.
                        ListKind.TODO -> addStyle(boxSpace, sign, sign + 1)
                        ListKind.DONE -> {
                            addStyle(boxSpace, sign, sign + 1)
                            addStyle(SpanStyle(color = colors.muted, textDecoration = TextDecoration.LineThrough), start + marker.length, end)
                        }
                        ListKind.BULLET, ListKind.NUMBER ->
                            addStyle(SpanStyle(color = colors.phone, fontWeight = FontWeight.SemiBold), sign, start + marker.length)
                    }
                }
            }
            start = end + 1
        }
    }

    override fun equals(other: Any?): Boolean = other is NoteLook && other.doc == doc && other.colors === colors

    override fun hashCode(): Int = doc.hashCode()
}

@Composable
private fun Toolbar(note: OpenNote) {
    note.revision // read, so that the lit buttons follow the cursor
    val editor = note.editor
    Column(Modifier.fillMaxWidth().background(Look.colors.panel)) {
        Divider()
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val list = editor.listKind()
            ToolBtn(Icons.Tasks, "Tehtävälista", on = list == ListKind.TODO || list == ListKind.DONE) { note.change { toggleList(ListKind.TODO) } }
            ToolBtn(Icons.Bullets, "Luettelo", on = list == ListKind.BULLET) { note.change { toggleList(ListKind.BULLET) } }
            ToolBtn(Icons.Numbers, "Numeroitu luettelo", on = list == ListKind.NUMBER) { note.change { toggleList(ListKind.NUMBER) } }
            ToolBtn(Icons.Heading, "Väliotsikko", on = editor.headingLevel() > 0) { note.change { cycleHeading() } }
            ToolBtn(Icons.Bold, "Lihavointi", on = editor.isStyleOn(RichText.BOLD)) { note.change { toggleStyle(RichText.BOLD) } }
            ToolBtn(Icons.Italic, "Kursivointi", on = editor.isStyleOn(RichText.ITALIC)) { note.change { toggleStyle(RichText.ITALIC) } }
            ToolBtn(Icons.Strike, "Yliviivaus", on = editor.isStyleOn(RichText.STRIKE)) { note.change { toggleStyle(RichText.STRIKE) } }
            ToolBtn(Icons.Undo, "Kumoa", enabled = editor.canUndo) { note.change { undo() } }
            ToolBtn(Icons.Redo, "Tee uudelleen", enabled = editor.canRedo) { note.change { redo() } }
        }
    }
}

// ---------------------------------------------------------------------- passwords

private val passwordKeyboard = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done)

@Composable
private fun UnlockView(note: OpenNote) {
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        try {
            focus.requestFocus()
        } catch (_: IllegalStateException) {
        }
    }

    fun open() {
        if (busy || password.isEmpty()) return
        busy = true
        wrong = false
        val tried = password
        scope.launch {
            val opened = withContext(Dispatchers.Default) { note.unlock(tried) }
            busy = false
            if (opened) {
                password = ""
                note.refresh()
            } else {
                wrong = true
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 380.dp).padding(top = 40.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Glyph(Icons.Lock, Look.colors.phone, 26.dp)
                Txt(note.title.text.ifBlank { NoteInfo.LOCKED }, style = Look.type.headline)
            }
            Field(
                password, { password = it }, "Salasana", Modifier.focusRequester(focus), look = PasswordVisualTransformation(),
                keyboard = passwordKeyboard, actions = KeyboardActions(onDone = { open() }),
            )
            if (wrong) Hint("Salasana ei ole oikea.", color = Look.colors.danger)
            Btn(if (busy) "Avataan…" else "Avaa", kind = ButtonKind.MAIN, enabled = !busy && password.isNotEmpty()) { open() }
        }
    }
}

@Composable
private fun PasswordQuestion(isLocked: Boolean, onClose: () -> Unit, onSet: (String) -> Unit, onRemove: () -> Unit) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    Overlay(onClose) {
        Txt(if (isLocked) "Vaihda salasana" else "Suojaa salasanalla", style = Look.type.headline)
        Hint(
            "Tekstiä ei voi lukea ilman salasanaa kummallakaan laitteella. Otsikko näkyy listassa. " +
                "Unohtunutta salasanaa ei voi palauttaa millään tavalla.",
        )
        Field(first, { first = it }, "Uusi salasana", look = PasswordVisualTransformation(), keyboard = passwordKeyboard.copy(imeAction = ImeAction.Next))
        Field(second, { second = it }, "Salasana uudelleen", look = PasswordVisualTransformation(), keyboard = passwordKeyboard)
        val differ = second.isNotEmpty() && first != second
        if (differ) Hint("Salasanat eivät ole samat.", color = Look.colors.danger)
        Buttons {
            Btn("Ota käyttöön", kind = ButtonKind.MAIN, enabled = first.isNotEmpty() && first == second) { onSet(first) }
            if (isLocked) Btn("Poista salasana", onClick = onRemove)
            Btn("Peruuta", onClick = onClose)
        }
    }
}
