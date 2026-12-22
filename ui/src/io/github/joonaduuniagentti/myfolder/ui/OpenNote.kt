package io.github.joonaduuniagentti.myfolder.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.joonaduuniagentti.myfolder.core.notes.Markdown
import io.github.joonaduuniagentti.myfolder.core.notes.NoteContent
import io.github.joonaduuniagentti.myfolder.core.notes.NoteEditor
import io.github.joonaduuniagentti.myfolder.core.notes.NoteEvent
import io.github.joonaduuniagentti.myfolder.core.notes.NoteInfo
import io.github.joonaduuniagentti.myfolder.core.notes.NoteMerge
import io.github.joonaduuniagentti.myfolder.core.notes.NoteSession
import io.github.joonaduuniagentti.myfolder.core.sync.Texts
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * The note in the editor: what is on the screen, and the storing of it. The screen's thread
 * owns everything that is shown; files are touched only in [store], on background threads.
 */
@Stable
class OpenNote internal constructor(private val session: NoteSession) {
    val id: String? get() = session.id

    /** True for a new note into which nothing has been written. */
    val isFresh: Boolean get() = session.id == null && title.text.isBlank() && body.text.isBlank()

    val startedNew: Boolean = session.id == null

    internal val editor = NoteEditor(Markdown.read(session.content.body))

    var title by mutableStateOf(TextFieldValue(session.content.title))
        private set
    var body by mutableStateOf(TextFieldValue(editor.doc.text))
        private set

    /** Grows whenever the text, its formatting or the selection changes, so that the screen looks again. */
    var revision by mutableIntStateOf(0)
        private set

    var needsPassword by mutableStateOf(session.needsPassword)
        private set
    var isLocked by mutableStateOf(session.isLocked)
        private set
    var isPinned by mutableStateOf(session.isPinned)
        private set

    /** The note was deleted on the other device while it was open here. */
    var isDeleted by mutableStateOf(false)
        private set

    /** There is nothing left to show: the note was deleted for good on the other device. */
    var isGone by mutableStateOf(false)
        private set
    var savedState by mutableStateOf(Saved.NOTHING)
        private set

    /** Why the note could not be stored, while [savedState] is FAILED. */
    var problem by mutableStateOf("")
        private set

    /** Something the writer should know about, until it is put away. */
    var event by mutableStateOf<NoteEvent?>(null)
        private set

    fun eventSeen() {
        session.eventSeen()
        event = null
    }

    enum class Saved { NOTHING, WRITING, STORED, FAILED }

    @Volatile
    private var dirty = false
    private var editedAt = 0L

    // ---- typing and buttons, on the screen's thread ----

    fun onTitle(value: TextFieldValue) {
        if (value.text != title.text) edited()
        title = value.copy(annotatedString = androidx.compose.ui.text.AnnotatedString(value.text.replace("\n", " ")))
    }

    fun onBody(value: TextFieldValue) {
        val before = editor.doc
        editor.onChange(value.text, value.selection.min, value.selection.max)
        // The keyboard's own unfinished word is kept as long as the text is what it wrote.
        if (editor.doc.text == value.text) body = value else showEditor()
        if (editor.doc != before) edited()
        revision++
    }

    /** Runs one of the editor's buttons. */
    internal fun change(action: NoteEditor.() -> Unit) {
        val before = editor.doc
        editor.action()
        if (editor.doc != before) edited()
        if (editor.doc.text != body.text || editor.selectionStart != body.selection.min || editor.selectionEnd != body.selection.max) showEditor()
        revision++
    }

    private fun showEditor() {
        body = TextFieldValue(editor.doc.text, TextRange(editor.selectionStart, editor.selectionEnd))
    }

    private fun edited() {
        dirty = true
        editedAt = System.currentTimeMillis()
        savedState = Saved.WRITING
    }

    private fun shown() = NoteContent(title.text, Markdown.write(editor.doc))

    // ---- storing ----

    private val storing = ReentrantLock()
    private val tickets = AtomicLong()
    private var lastTicket = 0L

    /** What the other device brought (second), and what was on the screen when it was asked (first). Guarded by [storing]. */
    private var unshown: Pair<NoteContent, NoteContent>? = null

    /**
     * Stores [content] and notes what the other device has written. Blocks; never on the
     * screen's thread. [by] does the storing, and returns what should be shown instead, if anything.
     */
    private fun store(content: NoteContent, ticket: Long, close: Boolean = false, by: (NoteContent) -> NoteContent? = session::sync) {
        storing.withLock {
            if (ticket < lastTicket) return // something newer has been stored already
            lastTicket = ticket
            val waiting = unshown
            val joined = if (waiting == null) content else join(waiting, content)
            val news = by(joined)
            unshown = when {
                news != null -> content to news
                waiting != null -> content to joined
                else -> null
            }
            if (close) session.close()
        }
    }

    private fun join(change: Pair<NoteContent, NoteContent>, now: NoteContent): NoteContent =
        if (now == change.first) change.second
        else NoteContent(
            if (now.title == change.first.title) change.second.title else now.title,
            NoteMerge.merge(change.first.body, now.body, change.second.body),
        )

    /** Shows what the other device brought. On the screen's thread. */
    private fun showNews() {
        if (!storing.tryLock()) return // being stored right now: on the next round
        try {
            unshown?.let { change ->
                val next = join(change, shown())
                unshown = null
                if (next.title != title.text) title = TextFieldValue(next.title, TextRange(title.selection.end.coerceAtMost(next.title.length)))
                if (next.body != Markdown.write(editor.doc)) {
                    editor.reset(Markdown.read(next.body))
                    showEditor()
                }
                revision++
            }
            if (session.needsPassword != needsPassword) {
                needsPassword = session.needsPassword
                editor.reset(Markdown.read(session.content.body))
                showEditor()
            }
            isLocked = session.isLocked
            isPinned = session.isPinned
            isDeleted = session.isDeleted
            isGone = session.isGone
            event = session.event
        } finally {
            storing.unlock()
        }
    }

    /**
     * One round of keeping the note stored and up to date; the editor calls this a few times a
     * second while it is open. [io] runs its work on a background thread and waits for it.
     */
    internal suspend fun round(io: suspend (() -> Unit) -> Unit) {
        val now = System.currentTimeMillis()
        val pause = now - editedAt
        val since = now - roundAt
        // Written text is stored after a short pause, or every few seconds if there is none.
        val due = if (dirty) pause > 700 || since > 5_000 else since > 1_200
        if (due && !needsPassword) {
            roundAt = now
            val content = shown()
            val ticket = tickets.incrementAndGet()
            val wasDirty = dirty
            dirty = false
            var thrown: Exception? = null
            io {
                try {
                    store(content, ticket)
                } catch (e: Exception) {
                    thrown = e
                }
            }
            val failure = thrown
            if (failure != null) {
                dirty = dirty || wasDirty // tried again on the next round
                if (wasDirty) {
                    problem = Texts.noteProblem(failure)
                    savedState = Saved.FAILED
                    editedAt = System.currentTimeMillis()
                }
            } else if (wasDirty && !dirty) {
                savedState = if (session.id == null) Saved.NOTHING else Saved.STORED
            }
        }
        showNews()
    }

    private var roundAt = 0L

    /**
     * Stores the last changes on a thread of its own, for when the editor is left. [onFailure]
     * is called there if they could not be stored: the text is then only in this object.
     */
    internal fun finish(close: Boolean, onFailure: () -> Unit = {}): Thread {
        val content = shown()
        val ticket = tickets.incrementAndGet()
        val locked = needsPassword
        dirty = false
        return thread(name = "myfolder-note") {
            try {
                if (!locked) store(content, ticket, close)
                if (!dirty && savedState != Saved.NOTHING) savedState = if (session.id == null) Saved.NOTHING else Saved.STORED
            } catch (e: Exception) {
                dirty = true // tried again on the next round, if there is one
                problem = Texts.noteProblem(e)
                savedState = Saved.FAILED
                onFailure()
            }
        }
    }

    /** What to call the note when it is not on the screen. */
    internal val name: String
        get() = title.text.ifBlank { body.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: NoteInfo.UNTITLED }.take(60)

    // ---- password and pin; these block, so on a background thread ----

    internal fun unlock(password: String): Boolean = session.unlock(password)

    /** The locked note has everything that is on the screen, and what the other device has written meanwhile. */
    internal fun lock(password: String, content: NoteContent) = store(content, tickets.incrementAndGet()) { session.lock(password, it) }

    internal fun removeLock(content: NoteContent) = store(content, tickets.incrementAndGet()) { session.removeLock(it) }

    internal fun setPinned(pinned: Boolean, content: NoteContent) {
        store(content, tickets.incrementAndGet())
        session.setPinned(pinned)
    }

    internal fun contentNow(): NoteContent = shown()

    /** Looks at the session again after one of the calls above. On the screen's thread. */
    internal fun refresh() = showNews()
}
