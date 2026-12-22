package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.joonaduuniagentti.myfolder.core.tasks.Board
import io.github.joonaduuniagentti.myfolder.core.tasks.TasksStore
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the user does in the tasks, without a window. */
class TasksUiTest {
    private val base: Path = Files.createTempDirectory("myfolder-tasks-ui")
    private val store = TasksStore(base.resolve("shared"), base.resolve("state"), usable = { false })
    private val ui = TasksUi(store)

    @AfterTest
    fun clean() {
        store.close()
        base.toFile().deleteRecursively()
    }

    private fun list(name: String) = store.addList(ui.view.id, name)
    private fun texts(listId: String) = ui.lines(ui.board.list(listId)!!).map {
        when (it) {
            is ListLine.Item -> it.task.text
            is ListLine.Group -> "[${it.tag?.name ?: "-"} ${it.count}]"
            is ListLine.Done -> "(${it.count})"
            is ListLine.Nothing -> "tyhjä"
        }
    }.joinToString(" ")

    private fun id(text: String) = ui.board.lists.flatMap { it.tasks }.first { it.text == text }.id

    @Test
    fun theFirstTaskMakesTheFirstList() {
        ui.writeNew()
        assertEquals(TasksUi.NO_LIST, ui.addWish!!.id)
        ui.drafts[TasksUi.NO_LIST] = TextFieldValue("Maito @huomenna")
        assertTrue(ui.add(TasksUi.NO_LIST))
        val list = ui.lists.single()
        assertEquals("Maito", list.tasks.single().text)
        assertEquals(list.id, ui.addWish!!.id) // the field of the new list takes over
        assertNull(ui.drafts[TasksUi.NO_LIST])
        assertFalse(ui.add(list.id)) // nothing written
    }

    @Test
    fun linesOfAList() {
        val list = list("Ostokset")
        val shop = store.addTag("Kauppa")!!
        val car = store.addTag("Auto")!!
        for ((text, tags) in listOf("d" to listOf(), "c" to listOf(car, shop), "b" to listOf(shop), "a" to emptyList<String>(), "p" to listOf(car))) store.addTask(list, text, tags)
        store.togglePin(id("p"))
        assertEquals("p a b c d", texts(list))
        store.toggleDone(id("a"))
        assertEquals("p b c d (1)", texts(list))
        store.setShowDone(list, true)
        assertEquals("p b c d (1) a", texts(list))
        store.setGroupByTag(list, true)
        assertEquals("p [Kauppa 1] b [Auto 1] c [- 1] d (1) a", texts(list))
        ui.search = "AUTO"
        assertEquals("p [Auto 1] c", texts(list))
        ui.search = "olematon"
        assertEquals("tyhjä", texts(list))
    }

    @Test
    fun editingStoresOnlyWhatWasTouched() {
        val list = list("Lista")
        val task = store.addTask(list, "Vanha teksti")!!.id
        ui.startEdit(task)
        store.editTask(task, "Toisella laitteella muutettu")
        assertTrue(ui.commitEdit()) // opened and closed, nothing written
        assertEquals("Toisella laitteella muutettu", ui.board.task(task)!!.text)

        ui.startEdit(task)
        ui.editing!!.text = TextFieldValue("Uusi @31.12. 10:00")
        ui.commitEdit()
        assertEquals("Uusi", ui.board.task(task)!!.text)
        assertEquals(10, ui.board.task(task)!!.time!!.hour)
        ui.startEdit(task)
        ui.editing!!.text = TextFieldValue("jotain")
        ui.cancelEdit()
        assertEquals("Uusi", ui.board.task(task)!!.text)

        // Emptied: deleted, and brought back with one press.
        ui.startEdit(task)
        ui.editing!!.text = TextFieldValue("  ")
        assertFalse(ui.commitEdit())
        assertNull(ui.board.task(task))
        assertTrue(ui.toast!!.undo)
        ui.undo()
        assertEquals("Uusi", ui.board.task(task)!!.text)

        // Another task is opened while one is edited: the first is stored.
        val other = store.addTask(list, "Toinen")!!.id
        ui.startEdit(task)
        ui.editing!!.text = TextFieldValue("Tallentuu")
        ui.startEdit(other)
        assertEquals("Tallentuu", ui.board.task(task)!!.text)
        // So it is when another tab is looked at, or the app is left.
        val nav = Navigator(Tab.TASKS)
        val again = nav.tasksOf(store)
        assertTrue(again === nav.tasksOf(store))
        again.startEdit(other)
        again.editing!!.text = TextFieldValue("Välilehti vaihtui")
        nav.show(Tab.HOME)
        assertEquals("Välilehti vaihtui", store.board.task(other)!!.text)
    }

    @Test
    fun movingWithTheKeyboard() {
        val a = list("A")
        val b = list("B")
        for (n in 4 downTo 1) store.addTask(a, "$n")
        store.togglePin(id("3"))
        assertEquals("3 1 2 4", texts(a))
        ui.nudge(id("1"), across = 0, down = 1)
        assertEquals("3 2 1 4", texts(a))
        ui.nudge(id("1"), across = 0, down = 1)
        assertEquals("3 2 4 1", texts(a))
        ui.nudge(id("1"), across = 0, down = 1) // already last
        ui.nudge(id("3"), across = 0, down = 1) // the only one that is pinned
        assertEquals("3 2 4 1", texts(a))
        ui.nudge(id("2"), across = 0, down = -1) // the first of those that are not
        assertEquals("3 2 4 1", texts(a))
        ui.nudge(id("4"), across = 1, down = 0)
        assertEquals("4", texts(b))
        assertEquals(b, ui.active!!.id)
        ui.nudge(id("4"), across = 1, down = 0) // no list there
        assertEquals("4", texts(b))
        assertEquals(id("2"), ui.neighbour(id("3"), 1))
        assertNull(ui.neighbour(id("3"), -1))
        ui.nudgeList(b, -1)
        assertEquals(listOf("B", "A"), ui.lists.map { it.name })
        ui.nudgeList(b, 1)
        assertEquals(listOf("A", "B"), ui.lists.map { it.name })
    }

    @Test
    fun viewsAndWhereATaskIs() {
        val home = list("Koti")
        ui.addView(Rect.Zero)
        assertTrue(ui.menu is TaskMenu.RenameView)
        assertEquals("Näkymä 2", ui.view.name)
        val task = store.addTask(ui.lists.single().id, "Töissä")!!.id
        ui.nextView(1)
        assertEquals(home, ui.active!!.id)
        store.toggleDone(task)
        ui.showCalendar(true)
        ui.reveal(task)
        assertFalse(ui.calendar)
        assertEquals("Näkymä 2", ui.view.name)
        assertTrue(ui.active!!.showDone) // it is finished: those have to be shown
        assertEquals(task, ui.taskWish!!.id)
        // The place is remembered over a restart.
        store.flush()
        assertEquals("Näkymä 2", TasksUi(store).view.name)
        ui.deleteView(ui.view)
        assertEquals("Päänäkymä", ui.view.name)
        ui.undo()
        assertEquals(2, ui.board.views.size)
        // Deleted on the other device while it is open here.
        ui.showView(ui.board.views[1].id)
        store.deleteView(ui.board.views[1].id)
        assertEquals("Päänäkymä", ui.view.name)
    }

    @Test
    fun bigListsAreDeletedOnlyAfterAsking() {
        val list = list("Pitkä")
        repeat(4) { store.addTask(list, "$it") }
        ui.askDeleteList(ui.board.list(list)!!)
        assertTrue(ui.menu is TaskMenu.DeleteList)
        assertNotNull(ui.board.list(list))
        ui.deleteList(ui.board.list(list)!!)
        assertNull(ui.board.list(list))
        val short = list("Lyhyt")
        ui.askDeleteList(ui.board.list(short)!!)
        assertNull(ui.board.list(short))
    }

    @Test
    fun enterOnThePhonesKeyboard() {
        fun value(text: String, cursor: Int = text.length) = TextFieldValue(text, TextRange(cursor))
        assertEquals("maito", enterPressed(value("maito"), value("maito\n"))!!.text)
        assertEquals("maito", enterPressed(value("mai"), value("maito\n"))!!.text) // a word finished at the same time
        assertEquals("ab", enterPressed(value("ab", 1), value("a\nb", 2))!!.text)
        assertNull(enterPressed(value(""), value("a\nb"))) // pasted
        assertNull(enterPressed(value(""), value("a\nb\n")))
        assertNull(enterPressed(value("a\n"), value("a\nb")))
        assertEquals("a\nb", withLineBreak(value("ab", 1)).text)
        assertEquals("a\n", withLineBreak(TextFieldValue("abc", TextRange(3, 1))).text)
    }

    /** The keyboard goes on from the old text until the field has been drawn empty. */
    @Test
    fun whatTheKeyboardDoesRightAfterEnter() {
        fun value(text: String, cursor: Int = text.length) = TextFieldValue(text, TextRange(cursor))
        val field = FieldText()
        fun enter(text: TextFieldValue) {
            field.drawn(TextFieldValue())
            assertEquals(text, field.changed(text))
            field.added()
        }
        enter(value("maito\n"))
        assertEquals("", field.changed(value("maito\n")).text) // the word is finished once more
        assertEquals("", field.changed(value("maito")).text)
        assertEquals("", field.changed(value("maitoa\n")).text)
        assertEquals(value("l"), field.changed(value("maito\nl")))
        assertEquals(value("leipä\n"), field.changed(value("maito\nleipä\n")))
        field.added()
        assertEquals("", field.changed(value("maito\nleipä\n")).text)
        assertEquals(value("v"), field.changed(value("maito\nleipä\nv")))
        field.drawn(value("v"))
        assertEquals(value("vo"), field.changed(value("vo")))

        enter(value("a\nb", 2)) // Enter in the middle of the text
        assertEquals("", field.changed(value("a\nb", 2)).text)
        assertEquals(value("x"), field.changed(value("a\nxb", 3)))
    }

    /** The other device deletes what is open here. */
    @Test
    fun whatIsOpenGoesWithWhatItIsAbout() {
        val list = list("L")
        val task = store.addTask(list, "x")!!
        ui.menu = TaskMenu.Schedule(task.id, Rect.Zero)
        store.deleteTask(task.id)
        assertNull(ui.menu)
        ui.menu = TaskMenu.OfList(list, Rect.Zero)
        ui.startRename(list)
        store.deleteList(list)
        assertNull(ui.menu)
        assertNull(ui.renaming)

        // A text that was being written is not thrown away: it brings the task back.
        val other = list("M")
        val edited = store.addTask(other, "vanha")!!
        ui.startEdit(edited.id)
        ui.editing!!.text = TextFieldValue("pitkä teksti")
        store.deleteTask(edited.id)
        assertEquals("pitkä teksti", ui.board.task(edited.id)!!.text)
        assertNull(ui.editing)
        assertNotNull(ui.toast)
        // Only looked at: it stays deleted.
        ui.startEdit(edited.id)
        store.deleteTask(edited.id)
        assertNull(ui.board.task(edited.id))
        assertNull(ui.editing)
    }

    /** What was written in a menu is stored however the menu is closed, except with Escape. */
    @Test
    fun whatWasWrittenInAMenuIsStored() {
        val task = store.addTask(list("L"), "x")!!
        fun time() = store.board.task(task.id)!!.time?.toString()
        fun write(text: String) = TaskMenu.Schedule(task.id, Rect.Zero).also {
            ui.menu = it
            it.time = text
        }
        write("14.30")
        ui.menu = null
        assertEquals("14:30", time())
        write("9")
        ui.finishWriting() // the app is left
        assertEquals("09:00", time())
        write("10")
        ui.cancelMenu()
        assertEquals("09:00", time())
        write("99")
        ui.menu = null
        assertEquals("09:00", time())
        write("")
        ui.menu = null
        assertNull(time())

        ui.addView(Rect.Zero)
        (ui.menu as TaskMenu.RenameView).name = "Mökki"
        ui.menu = null
        assertEquals("Mökki", ui.view.name)
        ui.menu = TaskMenu.RenameView(ui.view.id, Rect.Zero, ui.view.name).also { it.name = "Ei tätä" }
        ui.cancelMenu()
        assertEquals("Mökki", ui.view.name)

        // The name of a list, when another tab is chosen in the middle of writing it.
        val nav = Navigator(Tab.TASKS)
        val screen = nav.tasksOf(store)
        screen.addList()
        screen.renaming!!.text = TextFieldValue("Ostokset")
        nav.show(Tab.HOME)
        assertTrue(store.board.lists.any { it.name == "Ostokset" })
    }

    /** Only a part of a long list is on the screen when a task is let go at its bottom. */
    @Test
    fun droppingUnderTheLastOneThatIsSeen() {
        val list = list("L")
        for (c in 'j' downTo 'a') store.addTask(list, "$c")
        val seen = ui.board.list(list)!!.tasks.take(4).mapIndexed { n, task -> task.id to Rect(0f, n * 100f, 300f, n * 100f + 100) }
        fun below(y: Float, held: String = "a", from: List<Pair<String, Rect>> = seen) = ui.below(ui.board.list(list)!!, from, y, 0f, id(held))?.let { ui.board.task(it)!!.text }
        assertEquals("b", below(-20f))
        assertEquals("c", below(160f))
        assertEquals("e", below(380f)) // not the end of the whole list
        assertEquals("e", below(380f, held = "d"))
        val end = ui.board.list(list)!!.tasks.takeLast(2).mapIndexed { n, task -> task.id to Rect(0f, n * 100f, 300f, n * 100f + 100) }
        assertNull(below(190f, from = end))
        assertNull(below(10f, held = "j", from = end.takeLast(1)))
    }

    @Test
    fun theCalendarFollowsTheDay() {
        var now = LocalDateTime.of(2026, 12, 22, 20, 0)
        val screen = TasksUi(store) { now }
        screen.showCalendar(true)
        now = now.plusDays(3)
        screen.tick()
        assertEquals(LocalDate.of(2026, 12, 25), screen.from)
        screen.from = LocalDate.of(2027, 1, 8) // looked at on purpose
        now = now.plusDays(1)
        screen.tick()
        assertEquals(LocalDate.of(2027, 1, 8), screen.from)
    }

    @Test
    fun datesChangeWithTheClock() {
        var now = LocalDateTime.of(2026, 12, 22, 23, 59)
        val screen = TasksUi(store) { now }
        assertEquals(LocalDate.of(2026, 12, 22), screen.today)
        now = now.plusMinutes(2)
        screen.tick()
        assertEquals(LocalDate.of(2026, 12, 23), screen.today)
        val task = store.addTask(list("L"), "x")!!
        screen.inAnHour(task)
        assertEquals(LocalDateTime.of(2026, 12, 23, 1, 1), store.board.task(task.id)!!.let { it.due!!.atTime(it.time) })
        screen.setDue(store.board.task(task.id)!!, null)
        store.board.task(task.id)!!.let { assertTrue(it.due == null && it.time == null) }
        assertEquals(Board.DEFAULT_VIEW, screen.view.id)
    }
}
