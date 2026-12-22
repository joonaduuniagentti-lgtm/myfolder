package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.joonaduuniagentti.myfolder.core.tasks.Board
import io.github.joonaduuniagentti.myfolder.core.tasks.Repeat
import io.github.joonaduuniagentti.myfolder.core.tasks.Task
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskDates
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskList
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskPrefs
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskTag
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskView
import io.github.joonaduuniagentti.myfolder.core.tasks.TasksStore
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Remembers where something is on the screen, measured from the corner of the window. */
internal class Anchor {
    var rect: Rect = Rect.Zero
}

/** One line of a list on the screen. */
internal sealed class ListLine(val key: String) {
    class Item(val task: Task) : ListLine("t:" + task.id)

    /** The heading of the tasks with the same tag. */
    class Group(val tag: TaskTag?, val count: Int) : ListLine("g:" + (tag?.id ?: ""))

    class Done(val count: Int, val open: Boolean) : ListLine("done")

    class Nothing(val text: String) : ListLine("nothing")
}

/** The task that is being edited. */
internal class TaskEdit(val id: String, private val original: String, private val firstTags: List<String>) {
    var text by mutableStateOf(TextFieldValue(original, TextRange(original.length)))
    var tags by mutableStateOf(firstTags)

    /** A task that has tags shows only them at first. */
    var allTags by mutableStateOf(firstTags.isEmpty())

    /** What is not touched here is not stored, so that a change made on the other device meanwhile stays. */
    val changedText: String? get() = text.text.takeIf { it != original }
    val changedTags: List<String>? get() = tags.takeIf { it != firstTags }
}

/**
 * Tells a pressed Enter from pasted lines. The keyboard of a phone writes a line break when
 * Enter is pressed: then the text without it is returned, and null otherwise.
 */
internal fun enterPressed(before: TextFieldValue, after: TextFieldValue): TextFieldValue? {
    val cursor = after.selection.start
    if (!after.selection.collapsed || cursor == 0 || after.text[cursor - 1] != '\n') return null
    if (after.text.count { it == '\n' } != before.text.count { it == '\n' } + 1) return null
    return TextFieldValue(after.text.removeRange(cursor - 1, cursor), TextRange(cursor - 1))
}

/** Enter with Shift: a new line at the cursor. */
internal fun withLineBreak(value: TextFieldValue): TextFieldValue {
    val at = value.selection.min
    return TextFieldValue(value.text.replaceRange(at, value.selection.max, "\n"), TextRange(at + 1))
}

/**
 * Follows what the keyboard sees in a field that is emptied when its text has been added as a task.
 * The field is emptied only when it is drawn the next time, and until then the keyboard goes on
 * from the old text. Many keyboards touch the last word once more right after Enter: taken as such,
 * that would add the same task again or bring its text back into the field.
 */
internal class FieldText {
    private var held = TextFieldValue()
    private var done: TextFieldValue? = null

    /** The field has been drawn, so the keyboard sees [value] from now on. */
    fun drawn(value: TextFieldValue) {
        held = value
        done = null
    }

    /** The text has been added as a task, and the field waits to be emptied. */
    fun added() {
        done = held
    }

    /** The keyboard changed the text into [now]. Returns what of it has not been added yet. */
    fun changed(now: TextFieldValue): TextFieldValue {
        held = now
        val old = done ?: return now
        val before = old.text.take(old.selection.end)
        val after = old.text.drop(old.selection.end)
        if (now.text.length <= old.text.length || !now.text.startsWith(before) || !now.text.endsWith(after)) return TextFieldValue()
        val text = now.text.substring(before.length, now.text.length - after.length)
        fun at(place: Int) = (place - before.length).coerceIn(0, text.length)
        return TextFieldValue(text, TextRange(at(now.selection.start), at(now.selection.end)))
    }
}

/** The name of a list while it is written. */
internal class NameEdit(val listId: String, val original: String) {
    var text by mutableStateOf(TextFieldValue(original, TextRange(0, original.length)))
}

/** What is open on top of the lists, and beside what. */
internal sealed class TaskMenu(val anchor: Rect) {
    class OfList(val listId: String, anchor: Rect) : TaskMenu(anchor)
    class MoveList(val listId: String, anchor: Rect) : TaskMenu(anchor)
    class Views(anchor: Rect) : TaskMenu(anchor)
    class RenameView(val viewId: String, anchor: Rect, name: String) : TaskMenu(anchor) {
        /** Stored when the menu is closed, however that is done; null if it is not to be. */
        var name by mutableStateOf<String?>(name)
    }

    class Schedule(val taskId: String, anchor: Rect) : TaskMenu(anchor) {
        /** A time that has been written but not yet stored. It is stored when the menu is closed. */
        var time by mutableStateOf<String?>(null)
    }

    class DeleteList(val listId: String) : TaskMenu(Rect.Zero)
    class DeleteView(val viewId: String) : TaskMenu(Rect.Zero)
    class Help : TaskMenu(Rect.Zero)
}

/** Where a dragged thing would land: before [beforeId], or last. */
internal data class DropPlace(val listId: String?, val beforeId: String?)

/** A task or a list that is held by the mouse or the finger. All places are measured from the corner of the window. */
internal class TaskDrag(val task: Task?, val list: TaskList, val grab: Offset, val size: Size, at: Offset) {
    var at by mutableStateOf(at)
    var place by mutableStateOf<DropPlace?>(null)
}

/** Where a list is on the screen. Read only when something is dragged. */
internal class ListSpot {
    val state = LazyListState()
    var box: Rect = Rect.Zero
    var view: Rect = Rect.Zero
    var shown = false

    /** The visible tasks from top to bottom, with where each is. */
    fun tasks(): List<Pair<String, Rect>> {
        val info = state.layoutInfo
        return info.visibleItemsInfo.mapNotNull { item ->
            val key = item.key as? String ?: return@mapNotNull null
            if (!key.startsWith("t:")) return@mapNotNull null
            val top = view.top + item.offset - info.viewportStartOffset
            key.substring(2) to Rect(view.left, top, view.right, top + item.size)
        }
    }

    /** The middle of the [gap] after the last task that is not finished. */
    fun afterOpen(gap: Float): Float {
        val info = state.layoutInfo
        val done = info.visibleItemsInfo.firstOrNull { it.key == "done" }
        if (done != null) return view.top + done.offset - info.viewportStartOffset - gap / 2
        return (tasks().lastOrNull()?.second?.bottom ?: view.top) + gap / 2
    }
}

/** A line at the bottom that tells what was done. */
internal class Toast(val text: String, val undo: Boolean)

/** Asks for the keyboard to be moved to a task, or to the field for a new one. Each wish is its own, also for the same place. */
internal class Wish(val id: String)

/**
 * What the user is doing in the tasks. Kept outside the screens like the open note, so a half
 * written task is not lost when the phone is turned or another tab is looked at.
 */
class TasksUi(internal val store: TasksStore, private val clock: () -> LocalDateTime = LocalDateTime::now) {
    internal var board by mutableStateOf(store.board)
        private set

    /** What the dates are compared with. [tick] keeps it up to date. */
    internal var now by mutableStateOf(clock())
        private set
    internal val today: LocalDate get() = now.toLocalDate()

    private val watcher: () -> Unit = {
        synchronized(this) {
            val latest = store.board
            if (latest !== board) board = latest
        }
        letGoOfWhatIsGone()
    }

    /**
     * What is open here may have been deleted on the other device: a menu is closed, and a text
     * that was being written into a task brings the task back.
     */
    private fun letGoOfWhatIsGone() {
        val gone = when (val open = menu) {
            is TaskMenu.OfList -> board.list(open.listId) == null
            is TaskMenu.MoveList -> board.list(open.listId) == null || board.views.size < 2
            is TaskMenu.DeleteList -> board.list(open.listId) == null
            is TaskMenu.Schedule -> board.task(open.taskId) == null
            is TaskMenu.RenameView -> board.views.none { it.id == open.viewId }
            is TaskMenu.DeleteView -> board.views.none { it.id == open.viewId } || board.views.size < 2
            is TaskMenu.Views, is TaskMenu.Help, null -> false
        }
        if (gone) menu = null
        renaming?.let { if (board.list(it.listId) == null) renaming = null }
        editing?.let { if (board.task(it.id) == null) commitEdit() }
    }


    /** The store is not used any more, for example after the shared folder was changed. */
    fun detach() = store.unwatch(watcher)

    internal fun tick() {
        val before = today
        now = clock()
        // A calendar that begins from today goes on doing so: the app may stay open for weeks.
        if (today != before && from == before) from = today
    }

    // ---- where the user is

    private val prefs get() = store.prefs
    private var viewId by mutableStateOf(prefs[TaskPrefs.VIEW] ?: Board.DEFAULT_VIEW)
    private var activeId by mutableStateOf(prefs[TaskPrefs.LIST])

    internal val view: TaskView get() = board.view(viewId)
    internal val lists: List<TaskList> get() = board.listsOf(view.id)
    internal val active: TaskList? get() = lists.let { all -> all.firstOrNull { it.id == activeId } ?: all.firstOrNull() }

    internal var search by mutableStateOf("")
    internal var searching by mutableStateOf(false)
    internal var searchWish by mutableStateOf<Wish?>(null)

    internal fun startSearch() {
        if (calendar) showCalendar(false)
        searching = true
        searchWish = Wish("")
    }

    internal fun endSearch() {
        search = ""
        searching = false
    }

    internal var calendar by mutableStateOf(prefs[TaskPrefs.CALENDAR] == TaskPrefs.YES)
        private set
    internal var week by mutableStateOf(prefs[TaskPrefs.WEEK] != "0")
        private set

    /** The first day in the calendar. */
    internal var from by mutableStateOf(today)

    internal var circleRight by mutableStateOf(prefs[TaskPrefs.CIRCLE_RIGHT] == TaskPrefs.YES)
        private set

    internal fun activate(listId: String) {
        if (activeId == listId) return
        activeId = listId
        prefs[TaskPrefs.LIST] = listId
    }

    internal fun showCalendar(on: Boolean) {
        commitEdit()
        menu = null
        calendar = on
        if (on) from = today
        prefs[TaskPrefs.CALENDAR] = if (on) TaskPrefs.YES else null
    }

    internal fun showWeek(on: Boolean) {
        week = on
        prefs[TaskPrefs.WEEK] = if (on) null else "0"
    }

    internal fun setCircle(right: Boolean) {
        circleRight = right
        prefs[TaskPrefs.CIRCLE_RIGHT] = if (right) TaskPrefs.YES else null
    }

    internal fun showView(id: String, tell: Boolean = true) {
        menu = null
        if (view.id == id) return
        commitEdit()
        viewId = id
        prefs[TaskPrefs.VIEW] = id
        lists.firstOrNull()?.let { activate(it.id) }
        if (tell) toast = Toast("Näkymä: ${view.name}", undo = false)
    }

    internal fun nextView(step: Int) {
        val views = board.views
        if (views.size > 1) showView(views[(views.indexOfFirst { it.id == view.id } + step + views.size) % views.size].id)
    }

    /** Shows the task in its list, wherever it is. */
    fun reveal(taskId: String) {
        val task = board.task(taskId) ?: return
        val list = board.list(task.listId) ?: return
        search = ""
        if (calendar) showCalendar(false)
        val home = board.views.firstOrNull { it.id == list.viewId } ?: board.views.first()
        showView(home.id, tell = false)
        activate(list.id)
        if (task.done && !list.showDone) store.setShowDone(list.id, true)
        flash = taskId
        taskWish = Wish(taskId)
    }

    /** The task that was just looked for; it is marked for a moment. */
    internal var flash by mutableStateOf<String?>(null)
    internal var taskWish by mutableStateOf<Wish?>(null)
    internal var addWish by mutableStateOf<Wish?>(null)

    /** The keyboard goes to the field for a new task, in [listId] or in the list last used. */
    fun writeNew(listId: String? = null) {
        if (calendar) showCalendar(false)
        val target = lists.firstOrNull { it.id == listId } ?: active
        if (target == null) {
            addWish = Wish(NO_LIST)
            return
        }
        activate(target.id)
        addWish = Wish(target.id)
    }

    // ---- what is shown

    private fun found(task: Task, words: String): Boolean =
        words in task.text.lowercase() || board.tagsOf(task).any { words in it.name.lowercase() }

    internal fun visible(list: TaskList): List<Task> {
        val words = search.trim().lowercase()
        return if (words.isEmpty()) list.tasks else list.tasks.filter { found(it, words) }
    }

    internal fun lines(list: TaskList): List<ListLine> {
        val tasks = visible(list)
        val (done, open) = tasks.partition { it.done }
        val (pinned, others) = open.partition { it.pinned }
        val lines = ArrayList<ListLine>()
        pinned.mapTo(lines) { ListLine.Item(it) }
        if (list.groupByTag) {
            val byTag = others.groupBy { board.tagsOf(it).firstOrNull()?.id }
            for (tag in board.tags + null) {
                val group = byTag[tag?.id] ?: continue
                lines += ListLine.Group(tag, group.size)
                group.mapTo(lines) { ListLine.Item(it) }
            }
        } else {
            others.mapTo(lines) { ListLine.Item(it) }
        }
        if (tasks.isEmpty()) lines += ListLine.Nothing(if (search.isNotBlank()) "Ei osumia" else "Tyhjä lista. Lisää ensimmäinen tehtävä yllä.")
        if (done.isNotEmpty()) {
            val show = list.showDone || search.isNotBlank()
            lines += ListLine.Done(done.size, show)
            if (show) done.mapTo(lines) { ListLine.Item(it) }
        }
        return lines
    }

    // ---- writing

    internal val drafts = mutableStateMapOf<String, TextFieldValue>()
    internal val draftTags = mutableStateMapOf<String, List<String>>()

    internal var editing by mutableStateOf<TaskEdit?>(null)
        private set

    /** The list whose name is being written, and the name so far. */
    internal var renaming by mutableStateOf<NameEdit?>(null)
        private set

    internal fun startRename(listId: String) {
        finishRename()
        renaming = NameEdit(listId, board.list(listId)?.name ?: return)
    }

    internal fun finishRename(keep: Boolean = true) {
        val edit = renaming ?: return
        renaming = null
        if (keep && edit.text.text.trim() != edit.original) store.renameList(edit.listId, edit.text.text)
    }

    /** Stores whatever is being written, except the drafts of new tasks, which stay in their fields. */
    internal fun finishWriting() {
        commitEdit()
        finishRename()
        storeWritten(openMenu)
    }

    private var openMenu by mutableStateOf<TaskMenu?>(null)

    /** What is open on top of the lists. What was written in it is stored when it is closed or another one takes its place. */
    internal var menu: TaskMenu?
        get() = openMenu
        set(next) {
            val last = openMenu
            openMenu = next
            storeWritten(last)
        }

    private fun storeWritten(menu: TaskMenu?) {
        when (menu) {
            is TaskMenu.Schedule -> {
                val written = menu.time ?: return
                val time = TaskDates.clock(written)
                menu.time = null
                if (time == null && written.isNotEmpty()) return // not a time
                board.task(menu.taskId)?.let { if (it.time != time) setTime(it, time) } // emptied: no time
            }
            is TaskMenu.RenameView -> {
                val name = menu.name?.trim() ?: return
                if (name.isNotEmpty() && board.views.any { it.id == menu.viewId && it.name != name }) store.renameView(menu.viewId, name)
            }
            else -> {}
        }
    }

    /** Escape: what was written in the menu is not stored. */
    internal fun cancelMenu() {
        when (val open = openMenu) {
            is TaskMenu.Schedule -> open.time = null
            is TaskMenu.RenameView -> open.name = null
            else -> {}
        }
        menu = null
    }

    /** True on the phone, where the keyboard on the screen writes a line break when Enter is pressed. */
    internal var onPhone = false

    internal var toast by mutableStateOf<Toast?>(null)

    /** Where the field that has the keyboard is, if one of these has it; a press elsewhere closes it. */
    internal var writingIn: Anchor? = null

    /** Adds what is in the field of [listId]. False if there is nothing in it. */
    internal fun add(listId: String): Boolean {
        val target = listId.takeIf { it != NO_LIST }
        val task = store.addTask(target, drafts[listId]?.text ?: "", draftTags[listId] ?: emptyList(), view.id) ?: return false
        drafts.remove(listId)
        draftTags.remove(listId)
        activate(task.listId)
        if (target == null) addWish = Wish(task.listId)
        return true
    }

    internal fun startEdit(taskId: String) {
        if (editing?.id == taskId) return
        commitEdit()
        val task = board.task(taskId) ?: return
        menu = null
        activate(task.listId)
        editing = TaskEdit(taskId, task.text, task.tags.filter { board.tag(it) != null })
    }

    internal fun cancelEdit() {
        editing = null
    }

    /** Stores what was edited. True if the task is still there. */
    internal fun commitEdit(): Boolean {
        val edit = editing ?: return false
        editing = null
        val task = board.task(edit.id)
        val text = edit.changedText
        val tags = edit.changedTags
        if (task == null) {
            // Deleted on the other device meanwhile. What was written is not thrown away.
            if (!text.isNullOrBlank() && store.editTask(edit.id, text, revive = true)) toast = Toast("Tehtävä oli poistettu. Muokkaus toi sen takaisin.", undo = true)
            return board.task(edit.id) != null
        }
        if (text == null && tags == null) return true
        // The tags this device does not know yet are not shown, but they stay.
        val stays = store.editTask(edit.id, text ?: task.text, tags?.let { chosen -> chosen + task.tags.filter { board.tag(it) == null } })
        if (!stays) toast = Toast("Tehtävä poistettu", undo = true)
        return stays
    }

    // ---- actions

    internal fun toggle(taskId: String) {
        val next = store.toggleDone(taskId) ?: return
        toast = Toast("Seuraava kerta: ${TaskDates.show(next.due!!, next.time, today).replaceFirstChar { it.lowercase() }}", undo = true)
    }

    internal fun delete(taskId: String) {
        store.deleteTask(taskId)
        toast = Toast("Tehtävä poistettu", undo = true)
    }

    internal fun undo() {
        toast = if (store.undo()) null else Toast("Ei kumottavaa", undo = false)
    }

    internal fun addList() {
        commitEdit()
        if (calendar) showCalendar(false)
        val id = store.addList(view.id)
        activate(id)
        startRename(id)
    }

    /** Asks first if there is much in the list. */
    internal fun askDeleteList(list: TaskList) {
        if (list.tasks.size > 3) menu = TaskMenu.DeleteList(list.id) else deleteList(list)
    }

    internal fun deleteList(list: TaskList) {
        menu = null
        store.deleteList(list.id)
        toast = Toast("Lista ${list.name.ifBlank { "Nimetön" }} poistettu", undo = true)
    }

    internal fun clearDone(list: TaskList) {
        menu = null
        val count = store.clearDone(list.id)
        toast = Toast(if (count == 1) "1 valmis tehtävä poistettu" else "$count valmista tehtävää poistettu", undo = true)
    }

    internal fun moveListTo(listId: String, target: TaskView) {
        menu = null
        store.setListView(listId, target.id)
        toast = Toast("Lista siirretty näkymään ${target.name}", undo = true)
    }

    /** Moves the list one place left or right. */
    internal fun nudgeList(listId: String, step: Int) {
        val all = lists
        val at = all.indexOfFirst { it.id == listId }
        if (at < 0 || at + step !in all.indices) return
        store.moveList(listId, if (step < 0) all[at - 1].id else all.getOrNull(at + 2)?.id)
    }

    internal fun addView(anchor: Rect) {
        commitEdit()
        val id = store.addView()
        showView(id, tell = false)
        menu = TaskMenu.RenameView(id, anchor, view.name)
    }

    internal fun deleteView(target: TaskView) {
        menu = null
        store.deleteView(target.id)
        showView(board.views.first().id, tell = false)
        toast = Toast("Näkymä ${target.name} poistettu", undo = true)
    }

    internal fun setDue(task: Task, due: LocalDate?) = store.schedule(task.id, due, if (due == null) null else task.time, if (due == null) null else task.repeat)

    internal fun setTime(task: Task, time: LocalTime?) = store.schedule(task.id, task.due, time, task.repeat)

    internal fun setRepeat(task: Task, repeat: Repeat?) = store.schedule(task.id, task.due, task.time, repeat)

    internal fun inAnHour(task: Task) {
        val at = clock().plusHours(1)
        store.schedule(task.id, at.toLocalDate(), LocalTime.of(at.hour, at.minute), task.repeat)
    }

    /** Moves a task with the keyboard: one place up or down, or into the list beside. */
    internal fun nudge(taskId: String, across: Int, down: Int) {
        val task = board.task(taskId) ?: return
        val list = board.list(task.listId) ?: return
        if (down != 0) {
            val siblings = visible(list).filter { it.done == task.done && it.pinned == task.pinned }
            val at = siblings.indexOfFirst { it.id == taskId }
            if (at + down !in siblings.indices) return
            store.moveTask(taskId, list.id, if (down < 0) siblings[at - 1].id else siblings.getOrNull(at + 2)?.id ?: after(list, siblings.last()))
        } else {
            val all = lists
            val target = all.getOrNull(all.indexOfFirst { it.id == list.id } + across) ?: return
            store.moveTask(taskId, target.id, if (task.done) null else target.tasks.firstOrNull { !it.done }?.id)
            activate(target.id)
        }
        taskWish = Wish(taskId)
    }

    /** What comes after [task] in the list as it is stored, so that a move to the end of the pinned ones stays among them. */
    private fun after(list: TaskList, task: Task): String? = list.tasks.getOrNull(list.tasks.indexOfFirst { it.id == task.id } + 1)?.id

    /** The task above or below in the same list, as they are shown. */
    internal fun neighbour(taskId: String, step: Int): String? {
        val list = board.task(taskId)?.let { board.list(it.listId) } ?: return null
        val shown = lines(list).filterIsInstance<ListLine.Item>().map { it.task.id }
        return shown.getOrNull(shown.indexOf(taskId) + step)
    }

    // ---- dragging

    private val spots = HashMap<String, ListSpot>()

    internal fun spot(listId: String): ListSpot = spots.getOrPut(listId) { ListSpot() }

    internal var drag by mutableStateOf<TaskDrag?>(null)

    /** Where the lists are. */
    internal val boardAt = Anchor()

    /** The task at a place on the screen, unless it is the one being edited. */
    internal fun taskAt(at: Offset): Triple<Task, TaskList, Rect>? {
        val list = listAt(at) ?: return null
        val spot = spot(list.id)
        if (!spot.view.contains(at)) return null
        val (id, rect) = spot.tasks().firstOrNull { it.second.contains(at) } ?: return null
        if (id == editing?.id) return null
        return Triple(board.task(id) ?: return null, list, rect)
    }

    internal fun listAt(at: Offset): TaskList? = lists.firstOrNull { spot(it.id).let { spot -> spot.shown && spot.box.contains(at) } }

    /** Works out where what is dragged would land now. */
    internal fun aim() {
        val drag = drag ?: return
        val at = drag.at
        if (drag.task == null) {
            val others = lists.filter { it.id != drag.list.id && spot(it.id).shown }
            drag.place = DropPlace(null, others.firstOrNull { at.x < spot(it.id).box.center.x }?.id)
            return
        }
        // Between the lists the nearest one counts.
        val list = lists.filter { spot(it.id).shown }.minByOrNull { spot(it.id).box.let { box -> maxOf(box.left - at.x, at.x - box.right, 0f) } } ?: return
        val spot = spot(list.id)
        drag.place = DropPlace(list.id, below(list, spot.tasks(), at.y, spot.view.top, drag.task.id))
    }

    /**
     * The task before which something let go at the height [y] lands: the first one whose middle is
     * below. [seen] are the tasks on the screen, which may be only a part of a long list.
     */
    internal fun below(list: TaskList, seen: List<Pair<String, Rect>>, y: Float, top: Float, held: String): String? {
        val others = seen.filter { it.first != held }
        if (y < top) return others.firstOrNull()?.first
        others.firstOrNull { y < it.second.center.y }?.let { return it.first }
        // Under the last one that is seen, but perhaps not the last of the list.
        val all = lines(list).filterIsInstance<ListLine.Item>().map { it.task.id }.filter { it != held }
        val last = others.lastOrNull()?.first ?: return null
        return all.getOrNull(all.indexOf(last) + 1)
    }

    internal fun drop() {
        val drag = drag ?: return
        this.drag = null
        val place = drag.place ?: return
        if (drag.task == null) {
            store.moveList(drag.list.id, place.beforeId)
        } else {
            store.moveTask(drag.task.id, place.listId!!, place.beforeId)
            activate(place.listId)
        }
    }

    // Last, when everything above is in its place.
    init {
        store.watch(watcher)
        watcher() // something may have changed in between
    }

    internal companion object {
        /** Stands for the list that is made when the first task is added. */
        const val NO_LIST = ""
    }
}
