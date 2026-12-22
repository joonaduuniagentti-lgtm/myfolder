package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import io.github.joonaduuniagentti.myfolder.core.sync.Texts
import io.github.joonaduuniagentti.myfolder.core.tasks.DeletedGroup
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskPrefs
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The settings of the tasks. */
@Composable
internal fun TaskSettingsScreen(state: AppState, actions: AppActions, nav: Navigator, wide: Boolean) {
    val close = { nav.showTaskSettings = false }
    actions.OnBack(true) { close() }
    val store = actions.tasks()
    ListPage("Tehtävien asetukset", wide, close) {
        if (store == null) {
            Hint("Luetaan…")
            return@ListPage
        }
        val ui = remember(store) { nav.tasksOf(store) }
        Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Tags(ui)
            Panel {
                Txt("Ympyrän paikka", style = Look.type.section)
                Hint("Ympyrästä tehtävä merkitään valmiiksi.")
                Buttons {
                    Choice("Vasemmalla", !ui.circleRight) { ui.setCircle(false) }
                    Choice("Oikealla", ui.circleRight) { ui.setCircle(true) }
                }
            }
            actions.hotkeys()?.let { Shortcuts(ui, it) }
            ImportPanel(actions)
            ExportPanel(actions)
            DeletedPanel(ui)
        }
    }
}

@Composable
private fun Tags(ui: TasksUi) {
    var name by remember { mutableStateOf("") }
    fun add() {
        if (ui.store.addTag(name) != null) name = ""
    }
    Panel {
        Txt("Tägit", style = Look.type.section)
        Hint("Tägi on lyhyt merkki, jonka voi liittää tehtävään, esimerkiksi Kiireellinen tai Kauppa. Tägit tulevat valittaviksi, kun kirjoitat tehtävää.")
        for (tag in ui.board.tags) key(tag.id) { TagRow(ui, tag) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(
                name, { name = it.take(30) }, "Uusi tägi", Modifier.weight(1f),
                keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), actions = KeyboardActions(onAny = { add() }),
            )
            Btn("Lisää", kind = ButtonKind.MAIN, enabled = name.isNotBlank()) { add() }
        }
    }
}

@Composable
private fun TagRow(ui: TasksUi, tag: TaskTag) {
    var name by remember(tag.name) { mutableStateOf(tag.name) }
    var colors by remember { mutableStateOf(false) }
    var sure by remember { mutableStateOf(false) }
    fun store() {
        if (name.isBlank()) name = tag.name else if (name.trim() != tag.name) ui.store.renameTag(tag.id, name)
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { colors = !colors }.semantics { contentDescription = "Vaihda tägin ${tag.name} väriä" },
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(20.dp).clip(CircleShape).background(tone(tag.color))) }
            var had by remember { mutableStateOf(false) }
            // Also when the page is left with the name still being written.
            DisposableEffect(tag.id) { onDispose { if (had && ui.board.tag(tag.id) != null) store() } }
            Field(
                name, { name = it.take(30) }, "Tägin nimi",
                Modifier.weight(1f).onFocusChanged {
                    if (it.isFocused) had = true else if (had) store()
                },
                keyboard = KeyboardOptions(imeAction = ImeAction.Done), actions = KeyboardActions(onAny = { store() }),
            )
            IconBtn(Icons.Trash, "Poista tägi ${tag.name}") { sure = !sure }
        }
        if (colors) Swatches(tag.color) {
            colors = false
            ui.store.setTagColor(tag.id, it)
        }
        if (sure) {
            Hint("Tägi poistuu kaikista tehtävistä. Tehtävät jäävät.")
            Buttons {
                Btn("Poista tägi", kind = ButtonKind.DANGER) { ui.store.deleteTag(tag.id) }
                Btn("Peruuta") { sure = false }
            }
        }
    }
}

// ---------------------------------------------------------------------- the computer's shortcuts

private val named: Map<Key, String> = buildMap {
    val letters = listOf(
        Key.A, Key.B, Key.C, Key.D, Key.E, Key.F, Key.G, Key.H, Key.I, Key.J, Key.K, Key.L, Key.M, Key.N, Key.O, Key.P, Key.Q, Key.R, Key.S, Key.T, Key.U, Key.V, Key.W,
        Key.X, Key.Y, Key.Z,
    )
    letters.forEachIndexed { index, key -> put(key, "${'A' + index}") }
    listOf(Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine).forEachIndexed { index, key -> put(key, "$index") }
    listOf(Key.F1, Key.F2, Key.F3, Key.F4, Key.F5, Key.F6, Key.F7, Key.F8, Key.F9, Key.F10, Key.F11, Key.F12).forEachIndexed { index, key -> put(key, "F${index + 1}") }
}

/** "Ctrl+Alt+N" from the keys that are held, or null while there is no letter, number or F key among them. */
internal fun shortcutOf(event: KeyEvent): String? {
    val name = named[event.key] ?: return null
    val held = listOf("Ctrl" to event.isCtrlPressed, "Alt" to event.isAltPressed, "Shift" to event.isShiftPressed, "Win" to event.isMetaPressed).filter { it.second }.map { it.first }
    return (held + name).joinToString("+")
}

@Composable
private fun Shortcuts(ui: TasksUi, hotkeys: Hotkeys) {
    var note by remember { mutableStateOf(ui.store.prefs[TaskPrefs.QUICK_NOTE] == TaskPrefs.YES) }
    var space by remember { mutableStateOf(ui.store.prefs[TaskPrefs.SPACE_MINIMIZES] != "0") }
    Panel {
        Txt("Pikanäppäimet", style = Look.type.section)
        Hint("Nämä toimivat missä tahansa ohjelmassa, kun MyFolder on käynnissä.")
        ShortcutRow("Pikaikkuna uudelle tehtävälle", hotkeys, quick = true)
        ShortcutRow("MyFolder esiin ja pois", hotkeys, quick = false)
        Txt("Pikaikkunassa on ensin", style = Look.type.strong)
        Buttons {
            Choice("Tehtävä", !note) {
                note = false
                ui.store.prefs[TaskPrefs.QUICK_NOTE] = null
            }
            Choice("Muistiinpano", note) {
                note = true
                ui.store.prefs[TaskPrefs.QUICK_NOTE] = TaskPrefs.YES
            }
        }
        Toggle("Välilyönti pienentää ikkunan Tehtävät-välilehdellä, kun et kirjoita", space) {
            space = it
            ui.store.prefs[TaskPrefs.SPACE_MINIMIZES] = if (it) null else "0"
        }
    }
}

@Composable
private fun ShortcutRow(what: String, hotkeys: Hotkeys, quick: Boolean) {
    val colors = Look.colors
    var label by remember { mutableStateOf(hotkeys.label(quick)) }
    var problem by remember { mutableStateOf(hotkeys.problem(quick)) }
    var listening by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    LaunchedEffect(listening) { if (listening) requester.requestFocus() }

    fun change(keys: String?) {
        problem = hotkeys.change(quick, keys)
        label = hotkeys.label(quick)
        listening = false
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Txt(what, style = Look.type.strong)
        val shape = RoundedCornerShape(12.dp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.clip(shape).background(colors.background).border(1.dp, if (listening) colors.phone else colors.line, shape).focusRequester(requester)
                    .onPreviewKeyEvent { event ->
                        if (!listening) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyDown) {
                            if (event.key == Key.Escape) listening = false else shortcutOf(event)?.let { change(it) }
                        }
                        true
                    }.focusable().heightIn(min = 44.dp).padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) { Txt(if (listening) "Paina näppäimet…" else label.ifEmpty { "Ei käytössä" }, color = if (listening || label.isEmpty()) colors.muted else colors.text) }
            Btn(if (listening) "Peruuta" else "Vaihda") { listening = !listening }
            if (label.isNotEmpty() && !listening) TextBtn("Poista käytöstä") { change(null) }
        }
        problem?.let { Hint(it, color = colors.danger) }
    }
}

// ---------------------------------------------------------------------- the old app, and what was deleted

@Composable
private fun ImportPanel(actions: AppActions) {
    var here by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { here = withContext(Dispatchers.IO) { actions.hasOldTasks() } }
    Panel {
        Txt("Tuo tehtäviä", style = Look.type.section)
        Hint(
            if (here) "Vanhan Tehtävät-sovelluksen tiedot löytyivät tältä tietokoneelta. Listat, tehtävät, tägit ja näkymät tulevat tänne, ja muistiot tulevat muistiinpanoiksi. Vanhaan sovellukseen ei kosketa."
            else "Tee vanhassa Tehtävät-sovelluksessa tiedosto kohdasta Asetukset, Varmuuskopio, Vie tiedot tiedostoon, ja valitse se täällä. Myös MyFolderin oma varmuuskopio käy. Listat, tehtävät, tägit ja näkymät tulevat tänne, ja muistiot tulevat muistiinpanoiksi.",
        )
        Buttons {
            if (here) Btn("Tuo tiedot", kind = ButtonKind.MAIN) { actions.importOldTasks(choose = false) { outcome = it } }
            Btn("Valitse tiedosto") { actions.importOldTasks(choose = true) { outcome = it } }
        }
        outcome?.let { Txt(it, color = Look.colors.phone) }
    }
}

@Composable
private fun ExportPanel(actions: AppActions) {
    var outcome by remember { mutableStateOf<String?>(null) }
    Panel {
        Txt("Varmuuskopio", style = Look.type.section)
        Hint("Tallentaa näkymät, listat, tehtävät ja tägit tiedostoon. Sen voi tuoda takaisin edellisestä kohdasta painikkeella Valitse tiedosto.")
        Buttons { Btn("Vie tiedostoon") { actions.exportTasks { outcome = it } } }
        outcome?.let { Txt(it, color = Look.colors.phone) }
    }
}

@Composable
private fun DeletedPanel(ui: TasksUi) {
    var all by remember { mutableStateOf(false) }
    val groups: List<DeletedGroup> = remember(ui.board) { ui.store.deleted() }
    Panel {
        Txt("Poistetut", style = Look.type.section)
        if (groups.isEmpty()) {
            Hint("Poistetut tehtävät ja listat ovat täällä 30 päivää. Nyt täällä ei ole mitään.")
            return@Panel
        }
        Hint("Poistetut tehtävät ja listat ovat täällä 30 päivää.")
        for (group in if (all) groups else groups.take(8)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Txt(group.label, maxLines = 2)
                    Txt(Texts.dayAndClock(group.at, System.currentTimeMillis()), style = Look.type.small, color = Look.colors.muted)
                }
                Btn("Palauta") { ui.store.restore(group) }
            }
        }
        if (!all && groups.size > 8) TextBtn("Näytä kaikki (${groups.size})") { all = true }
    }
}
