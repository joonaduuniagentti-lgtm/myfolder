package io.github.joonaduuniagentti.myfolder.desktop

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import io.github.joonaduuniagentti.myfolder.core.tasks.TaskPrefs
import io.github.joonaduuniagentti.myfolder.ui.Hotkeys
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Keys that are pressed together, for example "Ctrl+Alt+N". */
internal class KeyCombination private constructor(val text: String, val modifiers: Int, val key: Int) {
    /** As people read it: "Ctrl + Alt + N". */
    val label: String get() = text.split('+').joinToString(" + ")

    companion object {
        private val held = mapOf("Alt" to 1, "Ctrl" to 2, "Shift" to 4, "Win" to 8)

        /** Null if [text] does not name exactly one key, or if it would take an ordinary key from every program. */
        fun of(text: String): KeyCombination? {
            val parts = text.split('+')
            val modifiers = parts.dropLast(1).map { held[it] ?: return null }
            val name = parts.last()
            val key = when {
                name.length == 1 && (name[0] in 'A'..'Z' || name[0] in '0'..'9') -> name[0].code
                name.matches(Regex("F([1-9]|1[0-2])")) -> 0x70 + name.drop(1).toInt() - 1
                else -> return null
            }
            // With Shift alone, writing capital letters would not work anywhere.
            if (modifiers.none { it != 4 }) return null
            return KeyCombination(text, modifiers.fold(0) { all, one -> all or one }, key)
        }
    }
}

/** The functions of Windows that are needed for the shortcuts, under their own names. */
@Suppress("FunctionName")
internal interface User32 : StdCallLibrary {
    fun RegisterHotKey(window: Pointer?, id: Int, modifiers: Int, key: Int): Boolean
    fun UnregisterHotKey(window: Pointer?, id: Int): Boolean
    fun GetMessage(message: Pointer, window: Pointer?, first: Int, last: Int): Int
    fun PeekMessage(message: Pointer, window: Pointer?, first: Int, last: Int, remove: Int): Boolean
    fun PostThreadMessage(thread: Int, message: Int, wide: Pointer?, long: Pointer?): Boolean
}

@Suppress("FunctionName")
internal interface Kernel32 : StdCallLibrary {
    fun GetCurrentThreadId(): Int
}

/**
 * Shortcuts that Windows tells of whichever program is in use. Windows sends them to the thread
 * that asked for them, so there is one thread that does nothing else.
 */
internal class GlobalKeys(private val onPress: (Int) -> Unit) {
    private val user: User32 = Native.load("user32", User32::class.java, W32APIOptions.DEFAULT_OPTIONS)
    private val kernel: Kernel32 = Native.load("kernel32", Kernel32::class.java, W32APIOptions.DEFAULT_OPTIONS)
    private val asked = ConcurrentLinkedQueue<() -> Unit>()
    private val ready = CountDownLatch(1)

    @Volatile
    private var threadId = 0

    init {
        thread(name = "myfolder-hotkeys", isDaemon = true) {
            val message = Memory(64) // a MSG: the kind is at 8, and its first value at 16
            threadId = kernel.GetCurrentThreadId()
            user.PeekMessage(message, null, 0, 0, 0) // makes the thread's queue, so that messages can be sent to it
            ready.countDown()
            while (user.GetMessage(message, null, 0, 0) > 0) {
                when (message.getInt(8)) {
                    HOTKEY -> onPress(message.getLong(16).toInt())
                    ASKED -> while (true) (asked.poll() ?: break)()
                }
            }
        }
    }

    /** Takes [keys] into use as the shortcut [id], in place of its old one. False if another program has them; then there is none. */
    fun set(id: Int, keys: KeyCombination?): Boolean {
        if (!ready.await(3, TimeUnit.SECONDS)) return false
        val outcome = CompletableFuture<Boolean>()
        asked += {
            user.UnregisterHotKey(null, id)
            outcome.complete(keys == null || user.RegisterHotKey(null, id, keys.modifiers or NO_REPEAT, keys.key))
        }
        user.PostThreadMessage(threadId, ASKED, null, null)
        return try {
            outcome.get(3, TimeUnit.SECONDS)
        } catch (_: Exception) {
            false
        }
    }

    private companion object {
        const val HOTKEY = 0x0312
        const val ASKED = 0x8000 + 1
        const val NO_REPEAT = 0x4000
    }
}

/** The two shortcuts of MyFolder and what the user has chosen for them. */
internal class AppHotkeys(private val prefs: () -> TaskPrefs?, onShow: () -> Unit, onQuick: () -> Unit) : Hotkeys {
    private val keys: GlobalKeys? = try {
        if (System.getProperty("os.name").startsWith("Windows")) GlobalKeys { id -> if (id == QUICK) onQuick() else onShow() } else null
    } catch (_: Throwable) {
        null // without them everything else works
    }
    private val problems = HashMap<Boolean, String>()

    private fun wanted(quick: Boolean): KeyCombination? {
        val chosen = prefs()?.get(name(quick)) ?: return KeyCombination.of(if (quick) "Ctrl+Alt+N" else "Ctrl+Alt+T")
        return KeyCombination.of(chosen)
    }

    private fun name(quick: Boolean) = if (quick) TaskPrefs.QUICK_HOTKEY else TaskPrefs.SHOW_HOTKEY

    private fun id(quick: Boolean) = if (quick) QUICK else SHOW

    /** Takes the shortcuts into use when the app starts. */
    @Synchronized
    fun start() {
        for (quick in listOf(true, false)) {
            val wanted = wanted(quick) ?: continue
            if (keys?.set(id(quick), wanted) != true) problems[quick] = taken(wanted)
        }
    }

    /** Asks again for those that another program had: it may have ended since. */
    @Synchronized
    fun retry() {
        for (quick in problems.keys.toList()) {
            val wanted = wanted(quick)
            if (wanted == null || keys?.set(id(quick), wanted) == true) problems.remove(quick)
        }
    }

    private fun taken(keys: KeyCombination) = "Pikanäppäin ${keys.label} ei ole käytettävissä: toinen ohjelma on varannut sen. Valitse toinen."

    @Synchronized
    override fun label(quick: Boolean): String = wanted(quick)?.label ?: ""

    @Synchronized
    override fun problem(quick: Boolean): String? = problems[quick]

    @Synchronized
    override fun change(quick: Boolean, keys: String?): String? {
        val prefs = prefs() ?: return "MyFolder ei ole vielä käynnissä."
        if (keys == null) {
            this.keys?.set(id(quick), null)
            prefs[name(quick)] = NONE
            problems.remove(quick)
            return null
        }
        if (keys in WRITTEN_WITH_ALTGR) {
            return "${keys.split('+').joinToString(" + ")} on sama kuin AltGr + ${keys.last()}, jolla kirjoitetaan merkki. Merkkiä ei voisi enää kirjoittaa missään ohjelmassa. Valitse toinen."
        }
        val wanted = KeyCombination.of(keys) ?: return "Pidä pohjassa Ctrl, Alt tai Win ja paina samalla kirjainta, numeroa tai F-näppäintä."
        if (wanted.text == wanted(!quick)?.text) return "Pikanäppäin ${wanted.label} on jo MyFolderin toisessa käytössä. Valitse toinen."
        if (this.keys?.set(id(quick), wanted) != true) {
            // The old one goes on working.
            wanted(quick)?.let { this.keys?.set(id(quick), it) }
            return taken(wanted)
        }
        prefs[name(quick)] = wanted.text
        problems.remove(quick)
        return null
    }

    private companion object {
        const val QUICK = 1
        const val SHOW = 2
        const val NONE = "-"

        /** For Windows AltGr is Ctrl and Alt together. On a Finnish keyboard these write @ £ $ € { [ ] } and µ. */
        val WRITTEN_WITH_ALTGR = "23457890EM".map { "Ctrl+Alt+$it" }.toSet()
    }
}
