package io.github.joonaduuniagentti.myfolder.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeyCombinationTest {
    @Test
    fun whatIsAShortcut() {
        KeyCombination.of("Ctrl+Alt+N")!!.let {
            assertEquals(3, it.modifiers)
            assertEquals(0x4E, it.key)
            assertEquals("Ctrl + Alt + N", it.label)
        }
        assertEquals(0x7B, KeyCombination.of("Win+F12")!!.key)
        assertEquals(0x31, KeyCombination.of("Ctrl+Shift+1")!!.key)
        // These would take an ordinary key from every program, or are not keys at all.
        for (bad in listOf("N", "Shift+N", "", "-", "Ctrl", "Ctrl+", "Ctrl+F13", "Ctrl+Ö", "Meta+N", "Ctrl+Alt")) assertNull(KeyCombination.of(bad), bad)
    }

    /** AltGr is Ctrl and Alt together: a shortcut like Ctrl+Alt+2 would make "@" impossible to write. */
    @Test
    fun theKeysThatWriteCharactersAreRefused() {
        val hotkeys = AppHotkeys({ TasksForTest.prefs() }, {}, {})
        assertTrue("AltGr" in hotkeys.change(quick = true, "Ctrl+Alt+2")!!)
        assertTrue("AltGr" in hotkeys.change(quick = true, "Ctrl+Alt+E")!!)
        assertNotNull(hotkeys.change(quick = true, "N"))
        assertTrue("toisessa" in hotkeys.change(quick = true, "Ctrl+Alt+T")!!) // the other one of MyFolder's own
        assertEquals("Ctrl + Alt + N", hotkeys.label(quick = true))
        assertNull(hotkeys.change(quick = true, null))
        assertEquals("", hotkeys.label(quick = true))
    }

    private object TasksForTest {
        private val base = java.nio.file.Files.createTempDirectory("myfolder-hotkeys")
        private val store = io.github.joonaduuniagentti.myfolder.core.tasks.TasksStore(base.resolve("shared"), base.resolve("state"), usable = { false })
        fun prefs() = store.prefs
    }
}
