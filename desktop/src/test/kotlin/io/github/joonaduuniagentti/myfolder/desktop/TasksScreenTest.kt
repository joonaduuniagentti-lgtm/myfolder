package io.github.joonaduuniagentti.myfolder.desktop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.test.withKeysDown
import io.github.joonaduuniagentti.myfolder.core.app.LinkState
import io.github.joonaduuniagentti.myfolder.core.tasks.TasksStore
import io.github.joonaduuniagentti.myfolder.ui.AppActions
import io.github.joonaduuniagentti.myfolder.ui.AppState
import io.github.joonaduuniagentti.myfolder.ui.MyFolderApp
import io.github.joonaduuniagentti.myfolder.ui.Navigator
import io.github.joonaduuniagentti.myfolder.ui.QuickPanel
import io.github.joonaduuniagentti.myfolder.ui.QuickState
import io.github.joonaduuniagentti.myfolder.ui.Tab
import io.github.joonaduuniagentti.myfolder.ui.ThemeChoice
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The tasks on the computer's screen, used with a keyboard and a mouse as a person would. */
@OptIn(ExperimentalTestApi::class)
class TasksScreenTest {
    private val base: Path = Files.createTempDirectory("myfolder-tasks-screen")
    private val store = TasksStore(base.resolve("shared"), base.resolve("state"), usable = { false })
    private val nav = Navigator(Tab.TASKS)

    @AfterTest
    fun clean() {
        store.close()
        base.toFile().deleteRecursively()
    }

    private fun screen(width: Int = 1240, height: Int = 760, steps: ComposeUiTest.() -> Unit) = runDesktopComposeUiTest(width, height) {
        val actions = object : AppActions() {
            override fun tasks() = store
        }
        val state = AppState(onPhone = false, version = "testi", linkState = LinkState.WAITING)
        setContent { MyFolderApp(state, actions, nav, ThemeChoice.DARK, faces) }
        steps()
    }

    private fun texts(list: String): List<String> = store.board.lists.first { it.name == list }.tasks.filter { !it.done }.map { it.text }

    private fun ComposeUiTest.field(list: String): SemanticsNodeInteraction = onNodeWithContentDescription("Lisää tehtävä listaan $list")

    private fun SemanticsNodeInteraction.keys(key: Key) = performKeyInput { pressKey(key) }

    private fun ComposeUiTest.waitForFocus(node: SemanticsNodeInteraction) {
        waitForIdle()
        node.assertIsFocused()
    }

    private fun twoLists() {
        val a = store.addList(store.board.views[0].id, "Koti")
        val b = store.addList(store.board.views[0].id, "Työ")
        for (text in listOf("kolmas", "toinen", "eka")) store.addTask(a, text)
        store.addTask(b, "raportti")
    }

    @Test
    fun aListAndItsTasksWithTheKeyboardAlone() = screen {
        field("Tehtävät").performClick()
        field("Tehtävät").performTextInput("Maito")
        field("Tehtävät").keys(Key.Enter)
        waitForFocus(field("Tehtävät")) // ready for the next one, now in a real list
        field("Tehtävät").performTextInput("Leipä @huomenna")
        field("Tehtävät").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) } }
        field("Tehtävät").performTextInput("ruis")
        field("Tehtävät").keys(Key.Enter)
        waitForIdle()
        assertEquals(listOf("Leipä\nruis", "Maito"), texts("Tehtävät"))

        // A new list: its name first, then straight to its first task.
        field("Tehtävät").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.L) } }
        waitForFocus(onNodeWithContentDescription("Listan nimi"))
        onNodeWithContentDescription("Listan nimi").performTextInput("Ostokset")
        onNodeWithContentDescription("Listan nimi").keys(Key.Enter)
        waitForFocus(field("Ostokset"))
        field("Ostokset").performTextInput("Juusto")
        field("Ostokset").keys(Key.Enter)
        waitForIdle()
        assertEquals(listOf("Juusto"), texts("Ostokset"))
        // Back to the first list, and Escape empties the field.
        field("Ostokset").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.One) } }
        waitForFocus(field("Tehtävät"))
        field("Tehtävät").performTextInput("turha")
        field("Tehtävät").keys(Key.Escape)
        waitForIdle()
        onNodeWithText("turha").assertDoesNotExist()
    }

    /** On a Finnish keyboard "@" is AltGr and 2, and AltGr is Ctrl and Alt together. */
    @Test
    fun theAtSignIsNotAShortcut() = screen {
        twoLists()
        waitForIdle()
        field("Koti").performClick()
        field("Koti").performTextInput("Soita ")
        field("Koti").performKeyInput { withKeysDown(listOf(Key.CtrlLeft, Key.AltRight)) { pressKey(Key.Two) } }
        waitForFocus(field("Koti"))
        field("Koti").performTextInput("@pe")
        field("Koti").keys(Key.Enter)
        waitForIdle()
        assertTrue(store.board.lists.first { it.name == "Koti" }.tasks.first { it.text == "Soita" }.due != null)
        assertEquals(1, texts("Työ").size)
    }

    @Test
    fun editingSavesWithEnterAndByPressingElsewhere() = screen {
        twoLists()
        waitForIdle()
        onNodeWithText("eka").performClick()
        val editor = onNodeWithContentDescription("Tehtävän teksti")
        waitForFocus(editor)
        editor.performTextReplacement("eka muutettu")
        editor.keys(Key.Enter)
        waitForIdle()
        assertEquals("eka muutettu", texts("Koti")[0])
        // The task has the keyboard now: F2 opens it, Escape leaves it as it was.
        onNodeWithText("eka muutettu").keys(Key.F2)
        waitForFocus(editor)
        editor.performTextReplacement("hylätään")
        editor.keys(Key.Escape)
        waitForIdle()
        assertEquals("eka muutettu", texts("Koti")[0])
        // A press on an empty place stores.
        onNodeWithText("toinen").performClick()
        waitForFocus(editor)
        editor.performTextReplacement("toinen muutettu")
        onNodeWithText("MyFolder").performMouseInput { click(Offset(5f, 300f)) }
        waitForIdle()
        onAllNodesWithContentDescription("Tehtävän teksti").fetchSemanticsNodes().let { nodes ->
            if (nodes.isNotEmpty()) onNodeWithContentDescription("Lisää tehtävä listaan Työ").performClick()
        }
        waitForIdle()
        assertEquals("toinen muutettu", texts("Koti")[1])
    }

    @Test
    fun movingAndFinishingWithTheKeyboard() = screen {
        twoLists()
        waitForIdle()
        onNodeWithText("eka").performClick()
        onNodeWithContentDescription("Tehtävän teksti").keys(Key.Escape)
        waitForIdle()
        onNodeWithText("eka").performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionDown) } }
        waitForIdle()
        assertEquals(listOf("toinen", "eka", "kolmas"), texts("Koti"))
        onNodeWithText("eka").performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionRight) } }
        waitForIdle()
        assertEquals(listOf("eka", "raportti"), texts("Työ"))
        onNodeWithText("eka").keys(Key.DirectionDown)
        waitForIdle()
        onNodeWithText("raportti").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals(listOf("eka"), texts("Työ"))
        onNodeWithText("Valmiit (1)").assertExists()
        // Deleted, and taken back.
        nav.showTask(store.board.lists.first { it.name == "Koti" }.tasks[0].id)
        waitForIdle()
        onNodeWithText("toinen").keys(Key.Delete)
        waitForIdle()
        assertEquals(listOf("kolmas"), texts("Koti"))
        onNodeWithText("Kumoa").performClick()
        waitForIdle()
        assertEquals(listOf("toinen", "kolmas"), texts("Koti"))
    }

    @Test
    fun draggingWithTheMouse() = screen {
        twoLists()
        waitForIdle()
        fun center(text: String) = onNodeWithText(text).fetchSemanticsNode().boundsInRoot.center
        val way = center("raportti") - center("kolmas") + Offset(0f, -30f)
        onNodeWithText("kolmas").performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(way / 10f) }
            release()
        }
        waitForIdle()
        assertEquals(listOf("eka", "toinen"), texts("Koti"))
        assertEquals(listOf("kolmas", "raportti"), texts("Työ"))
        assertTrue(onAllNodesWithContentDescription("Tehtävän teksti").fetchSemanticsNodes().isEmpty(), "a drag is not a press")

        // The other device deletes the task while it is held. (While something is held, the screen is never at rest.)
        mainClock.autoAdvance = false
        onNodeWithText("eka").performMouseInput {
            moveTo(center)
            press()
            repeat(5) { moveBy(Offset(0f, 8f)) }
        }
        mainClock.advanceTimeBy(100)
        store.deleteTask(store.board.lists.first { it.name == "Koti" }.tasks[0].id)
        mainClock.advanceTimeBy(100)
        onNodeWithText("toinen").performMouseInput { release() }
        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals(listOf("toinen"), texts("Koti"))
        assertEquals(listOf("kolmas", "raportti"), texts("Työ"))
    }

    @Test
    fun tagsSearchScheduleAndViews() = screen {
        twoLists()
        store.addTag("Kiire")
        waitForIdle()
        field("Koti").performClick()
        waitForIdle()
        onNodeWithText("Kiire").performClick()
        waitForFocus(field("Koti")) // choosing a tag does not take the keyboard away
        field("Koti").performTextInput("tägätty")
        field("Koti").keys(Key.Enter)
        waitForIdle()
        assertEquals(1, store.board.lists[0].tasks[0].tags.size)

        onNodeWithContentDescription("Hae tehtävistä").performTextInput("kiire")
        waitForIdle()
        onNodeWithText("eka").assertDoesNotExist()
        onNodeWithText("tägätty").assertExists()
        onNodeWithContentDescription("Tyhjennä kenttä").performClick()
        waitForIdle()
        onNodeWithText("eka").assertExists()

        // The day, the time and the repeating from the editor's button.
        onNodeWithText("eka").performClick()
        waitForIdle()
        onNodeWithText("Ajastus").performClick()
        waitForIdle()
        onNodeWithText("Huomenna").performClick()
        onNodeWithText("12.00").performClick()
        onNodeWithText("Viikoittain").performClick()
        onNodeWithText("Valmis").performClick()
        waitForIdle()
        store.board.lists[0].tasks.first { it.text == "eka" }.let {
            assertEquals(12, it.time!!.hour)
            assertEquals("weekly", it.repeat!!.key)
        }
        onNodeWithText("Huomenna 12.00").assertExists()

        // Another view, and back with the keyboard.
        onNodeWithContentDescription("Näkymä Päänäkymä. Vaihda näkymää").performClick()
        waitForIdle()
        onNodeWithText("Uusi näkymä").performClick()
        waitForIdle()
        onNodeWithContentDescription("Näkymän nimi").performTextReplacement("Mökki")
        onNodeWithText("Tallenna").performClick()
        waitForIdle()
        onNodeWithText("Mökki").assertExists()
        assertEquals(listOf("Päänäkymä", "Mökki"), store.board.views.map { it.name })
        onNodeWithContentDescription("Lisää tehtävä listaan Tehtävät").performClick()
        onNodeWithContentDescription("Lisää tehtävä listaan Tehtävät").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.PageUp) } }
        waitForIdle()
        onNodeWithText("raportti").assertExists()

        onNodeWithText("Kalenteri").performClick()
        waitForIdle()
        onNodeWithText("Viikko").assertExists()
        onNodeWithText("Lista").performClick()
        waitForIdle()
        onNodeWithText("Näytä seuraavat 2 viikkoa").assertExists()
        onNodeWithText("eka").performClick() // goes to the task in its list
        waitForIdle()
        onNodeWithText("raportti").assertExists()
    }

    /** A time written by hand holds when the window is closed with its main button, and a pasted line does not add itself. */
    @Test
    fun aTimeWrittenByHand() = screen {
        twoLists()
        waitForIdle()
        onNodeWithText("eka").performClick()
        waitForIdle()
        onNodeWithText("Ajastus").performClick()
        waitForIdle()
        onNodeWithContentDescription("14.30").performTextInput("8.45")
        waitForIdle()
        onNodeWithText("Valmis").performClick()
        waitForIdle()
        assertEquals("08:45", store.board.lists[0].tasks.first { it.text == "eka" }.time.toString())
        onNodeWithText("Tänään 8.45").performClick()
        waitForIdle()
        onNodeWithContentDescription("14.30").performTextReplacement("9")
        waitForIdle()
        onNodeWithText("Valmis").performClick()
        waitForIdle()
        assertEquals("09:00", store.board.lists[0].tasks.first { it.text == "eka" }.time.toString())

        field("Koti").performClick()
        field("Koti").performTextInput("liitetty rivi\n")
        waitForIdle()
        assertEquals(3, texts("Koti").size)
        field("Koti").keys(Key.Enter)
        waitForIdle()
        assertEquals("liitetty rivi", texts("Koti")[0])
        // The tab key moves on and does not leave a gap in the text.
        field("Koti").performTextInput("a")
        field("Koti").keys(Key.Tab)
        waitForIdle()
        assertEquals("a", nav.tasks!!.drafts.values.single().text)
    }

    /** The quick window: a task is written, its list chosen and the task added without touching the mouse. */
    @Test
    fun theQuickWindow() = runDesktopComposeUiTest(560, 400) {
        twoLists()
        val quick = QuickState().apply { open(store) }
        val actions = object : AppActions() {
            override fun tasks() = store
        }
        var closed = 0
        setContent { QuickPanel(quick, actions, ThemeChoice.DARK, faces, onClose = { closed++ }, onOpenMain = {}) }
        val text = onNodeWithContentDescription("Uusi tehtävä")
        waitForFocus(text)
        text.performTextInput("pikana @huomenna")
        text.keys(Key.Tab)
        text.keys(Key.Enter)
        waitForIdle()
        assertEquals("pikana", texts("Työ")[0])
        onNodeWithText("Lisätty listaan Työ").assertExists()
        text.performTextInput("toinen")
        text.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        text.keys(Key.Enter)
        waitForIdle()
        assertEquals("toinen", texts("Koti")[0])
        text.keys(Key.Escape)
        assertEquals(1, closed)
    }

    /** A narrow window has one list at a time, as on the phone. */
    @Test
    fun aNarrowWindow() = screen(width = 430) {
        twoLists()
        waitForIdle()
        onNodeWithText("Työ 1").performClick()
        waitForIdle()
        onNodeWithText("raportti").assertExists()
        field("Työ").performTextInput("uusi")
        field("Työ").keys(Key.Enter)
        waitForIdle()
        assertEquals(listOf("uusi", "raportti"), texts("Työ"))
        // Deleted on the other device while it is on the screen.
        store.deleteList(store.board.lists.first { it.name == "Työ" }.id)
        waitForIdle()
        onNodeWithText("eka").assertExists()
        onNodeWithContentDescription("Uusi lista").performClick()
        waitForFocus(onNodeWithContentDescription("Listan nimi"))
    }
}
